package com.arthur.refineloop.capability.units.compute;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.ComputeUnit;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.spi.UnitScope;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.capability.spi.annotation.CapabilityUnit;
import com.arthur.refineloop.config.ScreeningProperties;
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.entity.DailyBarEntity;
import com.arthur.refineloop.data.entity.DailyBasicEntity;
import com.arthur.refineloop.data.entity.StockBasicEntity;
import com.arthur.refineloop.data.entity.UnitFactEntity;
import com.arthur.refineloop.data.mapper.DailyBasicMapper;
import com.arthur.refineloop.data.mapper.DailyMapper;
import com.arthur.refineloop.data.mapper.StockBasicMapper;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.data.mapper.UnitFactMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 初筛基线单元（S1 末尾 serial 阶段，方案拍板；{@code BATCH} 粒度）。
 *
 * <p><b>职责</b>：对全池做硬过滤（~5000 → ~800 量级的第一道闸），并对通过者按同 run 的
 * 趋势/成长/估值事实做初筛排序（因子横截面归一 + 共享权重加权，缺因子重归一）。
 *
 * <p><b>为什么排 serial（S1 末尾）</b>：排序要消费同 run 的其它单元事实——并行阶段全部
 * 完成并落库后才能读到完整横截面（P1 编排接线属 T15，本单元只保证能力自洽）。
 *
 * <p><b>读取面</b>：当日横截面（停牌清单/成交额/流通市值）按「单日全量可接受」口径一次读取
 * 后在内存按池过滤（同 ValuationIndustryBaseline 的单日横截面先例）；维表按池分页；
 * 同 run 事实一次读入（一行一标的一单元，全市场约 1.5 万行 JSON，可接受）。
 *
 * <p><b>确定性</b>：时间只取 {@code ctx.tradeDate()}；同输入必同输出；不写库。
 */
@Slf4j
@Component
@CapabilityUnit(id = BaselineFactSchema.UNIT_ID, version = BaselineFactSchema.VERSION,
        type = UnitType.COMPUTE, scope = UnitScope.BATCH)
public class ScreenUniverseBaselineUnit implements ComputeUnit {

    /** 单页标的数：维表查询的页大小（沿估值单元的批量纪律）。 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    private final StockBasicMapper stockBasicMapper;
    private final DailyMapper dailyMapper;
    private final DailyBasicMapper dailyBasicMapper;
    private final TushareLookupMapper tushareLookupMapper;
    private final UnitFactMapper unitFactMapper;
    private final ScreeningProperties screeningProperties;
    private final ScoringProperties scoringProperties;
    private final int pageSize;

    /** 生产用构造器（Spring 装配；多构造器时必须显式标注，见估值单元同名注释）。 */
    @Autowired
    public ScreenUniverseBaselineUnit(StockBasicMapper stockBasicMapper,
                                      DailyMapper dailyMapper,
                                      DailyBasicMapper dailyBasicMapper,
                                      TushareLookupMapper tushareLookupMapper,
                                      UnitFactMapper unitFactMapper,
                                      ScreeningProperties screeningProperties,
                                      ScoringProperties scoringProperties) {
        this(stockBasicMapper, dailyMapper, dailyBasicMapper, tushareLookupMapper, unitFactMapper,
                screeningProperties, scoringProperties, DEFAULT_PAGE_SIZE);
    }

    /** 测试用：可改页大小以验证分页边界。 */
    ScreenUniverseBaselineUnit(StockBasicMapper stockBasicMapper,
                               DailyMapper dailyMapper,
                               DailyBasicMapper dailyBasicMapper,
                               TushareLookupMapper tushareLookupMapper,
                               UnitFactMapper unitFactMapper,
                               ScreeningProperties screeningProperties,
                               ScoringProperties scoringProperties,
                               int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize 必须为正数（当前 " + pageSize + "）");
        }
        this.stockBasicMapper = stockBasicMapper;
        this.dailyMapper = dailyMapper;
        this.dailyBasicMapper = dailyBasicMapper;
        this.tushareLookupMapper = tushareLookupMapper;
        this.unitFactMapper = unitFactMapper;
        this.screeningProperties = screeningProperties;
        this.scoringProperties = scoringProperties;
        this.pageSize = pageSize;
    }

    @Override
    public BatchFactResult computeBatch(FactContext ctx, StockPool pool) {
        if (ctx == null) {
            throw new IllegalArgumentException("FactContext 不能为空");
        }
        if (pool == null || pool.isEmpty()) {
            return BatchFactResult.empty();
        }
        String tradeDate = ctx.tradeDate();
        List<String> codes = pool.tsCodes();

        Set<String> suspended = new HashSet<>(tushareLookupMapper.selectSuspendedCodes(tradeDate));
        Map<String, StockBasicEntity> basicByCode = loadBasics(codes);
        Set<String> codeSet = new HashSet<>(codes);
        Map<String, BigDecimal> amountByCode = loadAmounts(codeSet, tradeDate);
        Map<String, BigDecimal> circMvByCode = loadCircMv(codeSet, tradeDate);
        Map<String, Map<String, BigDecimal>> factorsByCode = loadRunFactors(ctx);

        // 阶段一：逐标的硬过滤预判（需要全池通过者的成交额 min-max 做归一）
        Map<String, BaselineFactBuilder.BaselineInput> inputs = new LinkedHashMap<>();
        List<BigDecimal> passedAmounts = new ArrayList<>(codes.size());
        for (String code : codes) {
            Map<String, BigDecimal> factors = factorsByCode.getOrDefault(code, Map.of());
            BaselineFactBuilder.BaselineInput input = new BaselineFactBuilder.BaselineInput(
                    code, tradeDate, screeningProperties,
                    basicByCode.get(code), suspended.contains(code),
                    amountByCode.get(code), circMvByCode.get(code),
                    factors.get(BaselineFactSchema.FACTOR_TREND),
                    factors.get(BaselineFactSchema.FACTOR_GROWTH),
                    factors.get(BaselineFactSchema.FACTOR_VALUATION),
                    null, null, scoringProperties);
            inputs.put(code, input);
            if (BaselineFactBuilder.passesHardFilters(input)) {
                passedAmounts.add(amountByCode.get(code));
            }
        }
        BigDecimal minAmount = passedAmounts.stream().filter(java.util.Objects::nonNull)
                .min(BigDecimal::compareTo).orElse(null);
        BigDecimal maxAmount = passedAmounts.stream().filter(java.util.Objects::nonNull)
                .max(BigDecimal::compareTo).orElse(null);

        // 阶段二：补齐归一边界后组装事实
        List<FactResult> facts = new ArrayList<>(codes.size());
        for (String code : codes) {
            BaselineFactBuilder.BaselineInput raw = inputs.get(code);
            BaselineFactBuilder.BaselineInput bounded = new BaselineFactBuilder.BaselineInput(
                    raw.tsCode(), raw.tradeDate(), raw.screening(), raw.basic(), raw.suspended(),
                    raw.amountQian(), raw.circMvWan(), raw.trendN(), raw.growthN(), raw.valuationN(),
                    minAmount, maxAmount, raw.scoring());
            facts.add(BaselineFactBuilder.build(bounded));
        }
        long passedCount = facts.stream().filter(f -> Boolean.TRUE.equals(f.payload()
                .get(BaselineFactSchema.PASSED))).count();
        log.info("[{}] 批量初筛完成 tradeDate={} pool={} passed={} facts={} runId={}",
                unitId(), tradeDate, pool.size(), passedCount, facts.size(), ctx.runId());
        return new BatchFactResult(facts);
    }

    // ================================================================ 读取面

    private Map<String, StockBasicEntity> loadBasics(List<String> codes) {
        Map<String, StockBasicEntity> byCode = new HashMap<>();
        for (int from = 0; from < codes.size(); from += pageSize) {
            List<String> page = codes.subList(from, Math.min(from + pageSize, codes.size()));
            for (StockBasicEntity row : stockBasicMapper.selectByCodes(page)) {
                byCode.put(row.getTsCode(), row);
            }
        }
        return byCode;
    }

    private Map<String, BigDecimal> loadAmounts(Set<String> codeSet, String tradeDate) {
        Map<String, BigDecimal> byCode = new HashMap<>();
        for (DailyBarEntity row : dailyMapper.selectByTradeDate(tradeDate)) {
            if (codeSet.contains(row.getTsCode())) {
                byCode.putIfAbsent(row.getTsCode(), row.getAmount());
            }
        }
        return byCode;
    }

    private Map<String, BigDecimal> loadCircMv(Set<String> codeSet, String tradeDate) {
        Map<String, BigDecimal> byCode = new HashMap<>();
        for (DailyBasicEntity row : dailyBasicMapper.selectCrossSectionByTradeDate(tradeDate)) {
            if (codeSet.contains(row.getTsCode())) {
                byCode.putIfAbsent(row.getTsCode(), row.getCircMv());
            }
        }
        return byCode;
    }

    /**
     * 同 run 事实 → 逐标的因子值：趋势 = rs_percentile/100；成长 = growth_score；
     * 估值 = 1 − pe 分位/100（反向）。同键多行（重跑新版本）取 id 最大的一行。
     */
    private Map<String, Map<String, BigDecimal>> loadRunFactors(FactContext ctx) {
        Map<String, Map<String, BigDecimal>> byCode = new HashMap<>();
        if (ctx.runId().isBlank()) {
            return byCode;
        }
        // 查询按 (unit_id, ts_code, id) 升序；同键多行时「后行覆盖」即最新版本（只追加语义下 id 单调）
        Map<String, UnitFactEntity> latestByCode = new HashMap<>();
        for (UnitFactEntity fact : unitFactMapper.selectByRunId(ctx.runId(), ctx.tradeDate())) {
            String unitId = fact.getUnitId();
            boolean relevant = BaselineFactSchema.TREND_UNIT_ID.equals(unitId)
                    || BaselineFactSchema.GROWTH_UNIT_ID.equals(unitId)
                    || BaselineFactSchema.VALUATION_UNIT_ID.equals(unitId);
            if (!relevant) {
                continue;
            }
            latestByCode.put(unitId + "|" + fact.getTsCode(), fact);
        }
        latestByCode.values().forEach(fact -> {
            BigDecimal factor = extractFactor(fact);
            if (factor != null) {
                byCode.computeIfAbsent(fact.getTsCode(), k -> new HashMap<>())
                        .put(factorKey(fact.getUnitId()), factor);
            }
        });
        return byCode;
    }

    private String factorKey(String unitId) {
        return switch (unitId) {
            case BaselineFactSchema.TREND_UNIT_ID -> BaselineFactSchema.FACTOR_TREND;
            case BaselineFactSchema.GROWTH_UNIT_ID -> BaselineFactSchema.FACTOR_GROWTH;
            default -> BaselineFactSchema.FACTOR_VALUATION;
        };
    }

    /** 从事实 payload 抽因子并归一到 0~1；解析失败按缺因子处理（不抛异常）。 */
    private BigDecimal extractFactor(UnitFactEntity fact) {
        try {
            JSONObject payload = JSON.parseObject(fact.getPayload());
            if (payload == null) {
                return null;
            }
            return switch (fact.getUnitId()) {
                case BaselineFactSchema.TREND_UNIT_ID -> percentToRatio(
                        leafValue(payload, "trend", "rs_percentile"));
                case BaselineFactSchema.GROWTH_UNIT_ID ->
                        leafValue(payload, "growth", "growth_score");
                default -> BigDecimal.ONE.subtract(percentToRatio(
                        leafValue(payload, "percentile_3y", "pe_ttm")));
            };
        } catch (RuntimeException e) {
            log.warn("[{}] 解析同 run 事实失败 unitId={} tsCode={}，按缺因子处理",
                    unitId(), fact.getUnitId(), fact.getTsCode());
            return null;
        }
    }

    private static BigDecimal leafValue(JSONObject payload, String block, String key) {
        JSONObject blockObj = payload.getJSONObject(block);
        if (blockObj == null) {
            return null;
        }
        JSONObject leaf = blockObj.getJSONObject(key);
        return leaf == null ? null : leaf.getBigDecimal("value");
    }

    private static BigDecimal percentToRatio(BigDecimal percent) {
        return percent == null ? null
                : percent.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
    }
}
