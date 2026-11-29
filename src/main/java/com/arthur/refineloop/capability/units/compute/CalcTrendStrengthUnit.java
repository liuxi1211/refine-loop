package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.ComputeUnit;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.spi.UnitScope;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.capability.spi.annotation.CapabilityUnit;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.config.JudgmentProperties;
import com.arthur.refineloop.data.entity.DailyBarEntity;
import com.arthur.refineloop.data.entity.IndexDailyEntity;
import com.arthur.refineloop.data.mapper.DailyMapper;
import com.arthur.refineloop.data.mapper.IndexDailyMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 趋势强度计算单元（能力详案第 7 章 Spec B 的 compute 端，{@code BATCH} 粒度）。
 *
 * <p><b>职责</b>：对标的池逐标的产出「四均线站位 + 区间位置 + RS 相对强度（池内分位）+
 * 52 周高点距离 + 周振幅收缩比」的后复权事实。
 *
 * <p><b>两阶段横截面</b>：RS 分位必须看全池——先逐标的算 {@code rs_ratio}（阶段一，
 * {@link TrendFactBuilder#measure}），收集全池比率后用经验 CDF 求分位（阶段二，
 * {@link TrendFactBuilder#build}）。分页只影响内存，不影响分位口径。
 *
 * <p><b>复权口径</b>：个股用后复权价（{@code close × adj_factor}）；基准指数不做复权。
 *
 * <p><b>不变量</b>：输出行数 == 池内标的数；数据不足表达为 {@code DEGRADED/MISSING} + notes；
 * 同输入必同输出；不写库、不读 {@code LocalDate.now()}。
 */
@Slf4j
@Component
@CapabilityUnit(id = TrendFactSchema.UNIT_ID, version = TrendFactSchema.VERSION,
        type = UnitType.COMPUTE, scope = UnitScope.BATCH)
public class CalcTrendStrengthUnit implements ComputeUnit {

    /** 单页标的数（沿估值单元的批量纪律）。 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    private final DailyMapper dailyMapper;
    private final IndexDailyMapper indexDailyMapper;
    private final JudgmentProperties judgmentProperties;
    private final int pageSize;

    /** 生产用构造器（Spring 装配；多构造器时必须显式标注，见估值单元同名注释）。 */
    @Autowired
    public CalcTrendStrengthUnit(DailyMapper dailyMapper,
                                 IndexDailyMapper indexDailyMapper,
                                 JudgmentProperties judgmentProperties) {
        this(dailyMapper, indexDailyMapper, judgmentProperties, DEFAULT_PAGE_SIZE);
    }

    /** 测试用：可改页大小以验证分页边界。 */
    CalcTrendStrengthUnit(DailyMapper dailyMapper,
                          IndexDailyMapper indexDailyMapper,
                          JudgmentProperties judgmentProperties,
                          int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize 必须为正数（当前 " + pageSize + "）");
        }
        this.dailyMapper = dailyMapper;
        this.indexDailyMapper = indexDailyMapper;
        this.judgmentProperties = judgmentProperties;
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
        String windowStart = windowStart(tradeDate);
        // 阶段一：逐页读数并算原始度量（rs_ratio 随度量一起产出）
        BigDecimal indexReturn = indexReturnOf(
                indexDailyMapper.selectWindow(judgmentProperties.getBenchmarkIndexCode(),
                        windowStart, tradeDate));
        List<String> codes = pool.tsCodes();
        List<TrendFactBuilder.TrendMeasures> measures = new ArrayList<>(codes.size());
        List<BigDecimal> rsRatios = new ArrayList<>(codes.size());
        int pages = 0;
        for (int from = 0; from < codes.size(); from += pageSize) {
            List<String> page = codes.subList(from, Math.min(from + pageSize, codes.size()));
            for (Map.Entry<String, TrendFactBuilder.TrendMeasures> entry
                    : measurePage(page, tradeDate, windowStart, indexReturn).entrySet()) {
                measures.add(entry.getValue());
                if (entry.getValue().rsRatio() != null) {
                    rsRatios.add(entry.getValue().rsRatio());
                }
            }
            pages++;
        }

        // 阶段二：全池 RS 经验分位（升序副本，见 EmpiricalPercentile 契约）
        rsRatios.sort(java.util.Comparator.naturalOrder());
        List<FactResult> facts = new ArrayList<>(measures.size());
        for (int i = 0; i < measures.size(); i++) {
            TrendFactBuilder.TrendMeasures m = measures.get(i);
            BigDecimal percentile = EmpiricalPercentile.cdf(rsRatios, m.rsRatio());
            facts.add(TrendFactBuilder.build(codes.get(i), tradeDate, m, percentile));
        }
        log.info("[{}] 批量计算完成 tradeDate={} pool={} facts={} pages={} rsSamples={} benchmark={} runId={}",
                unitId(), tradeDate, pool.size(), facts.size(), pages, rsRatios.size(),
                judgmentProperties.getBenchmarkIndexCode(), ctx.runId());
        return new BatchFactResult(facts);
    }

    /** 单页：读整页窗口日线，按 ts_code 分组后逐标的度量。 */
    private Map<String, TrendFactBuilder.TrendMeasures> measurePage(List<String> page,
                                                                    String tradeDate,
                                                                    String windowStart,
                                                                    BigDecimal indexReturn) {
        List<DailyBarEntity> rows = dailyMapper.selectWindow(page, windowStart, tradeDate);
        Map<String, List<DailyBarEntity>> rowsByCode = new LinkedHashMap<>();
        for (String code : page) {
            rowsByCode.put(code, new ArrayList<>(TrendFactSchema.FULL_WINDOW_BARS));
        }
        if (rows != null) {
            for (DailyBarEntity row : rows) {
                List<DailyBarEntity> bucket = rowsByCode.get(row.getTsCode());
                if (bucket != null) {
                    bucket.add(row);
                }
            }
        }
        Map<String, TrendFactBuilder.TrendMeasures> result = new LinkedHashMap<>();
        rowsByCode.forEach((code, codeRows) -> result.put(code, TrendFactBuilder.measure(
                new TrendFactBuilder.TrendInput(code, codeRows, indexReturn))));
        return result;
    }

    /** 基准区间收益 = last/first − 1（收盘点位，不足两个有效收盘视为基准缺失）。 */
    private BigDecimal indexReturnOf(List<IndexDailyEntity> indexRows) {
        if (indexRows == null || indexRows.isEmpty()) {
            return null;
        }
        BigDecimal first = null;
        BigDecimal last = null;
        for (IndexDailyEntity row : indexRows) {
            if (row.getClose() != null) {
                if (first == null) {
                    first = row.getClose();
                }
                last = row.getClose();
            }
        }
        if (first == null || first.signum() <= 0) {
            return null;
        }
        return last.divide(first, 8, RoundingMode.HALF_UP).subtract(BigDecimal.ONE);
    }

    /**
     * 窗口起点：交易日往前推 {@code WINDOW_NATURAL_DAYS} 个自然日（理由同估值单元：不依赖交易日历）。
     */
    static String windowStart(String tradeDate) {
        return DateTimes.formatCompact(
                DateTimes.parseCompactDate(tradeDate).minusDays(TrendFactSchema.WINDOW_NATURAL_DAYS));
    }
}
