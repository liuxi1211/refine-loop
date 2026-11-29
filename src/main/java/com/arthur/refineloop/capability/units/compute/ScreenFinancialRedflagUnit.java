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
import com.arthur.refineloop.config.ScreeningProperties;
import com.arthur.refineloop.data.entity.FinaAuditEntity;
import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import com.arthur.refineloop.data.entity.PledgeStatEntity;
import com.arthur.refineloop.data.entity.ShareFloatEntity;
import com.arthur.refineloop.data.entity.StkHolderNumberEntity;
import com.arthur.refineloop.data.mapper.FinaAuditMapper;
import com.arthur.refineloop.data.mapper.FinaIndicatorMapper;
import com.arthur.refineloop.data.mapper.PledgeStatMapper;
import com.arthur.refineloop.data.mapper.ShareFloatMapper;
import com.arthur.refineloop.data.mapper.StkHolderNumberMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 财务红旗筛查单元（S2 硬伤剔除的 compute 端，{@code BATCH} 粒度）。
 *
 * <p><b>职责</b>：对标的池逐标的检查五类红旗（质押比例 / 近期解禁 / 审计非标 /
 * 扣非连续负增长 / 股东户数激增），产出 {@code passed} + 逐项红旗 + 逐源覆盖状态。
 *
 * <p><b>部分覆盖降级</b>（详案 7.3）：某数据源对该标的无有效数据 → 该项按未检处理并留痕，
 * 判定只基于已检项；缺数据不是红旗（那是 S0 数据门的职责）。
 *
 * <p><b>确定性</b>：时间只取 {@code ctx.tradeDate()}；阈值全部来自 {@link ScreeningProperties}；
 * 同输入必同输出；不写库。
 */
@Slf4j
@Component
@CapabilityUnit(id = RedFlagFactSchema.UNIT_ID, version = RedFlagFactSchema.VERSION,
        type = UnitType.COMPUTE, scope = UnitScope.BATCH)
public class ScreenFinancialRedflagUnit implements ComputeUnit {

    /** 单页标的数（沿估值单元的批量纪律）。 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    private final PledgeStatMapper pledgeStatMapper;
    private final ShareFloatMapper shareFloatMapper;
    private final FinaAuditMapper finaAuditMapper;
    private final FinaIndicatorMapper finaIndicatorMapper;
    private final StkHolderNumberMapper stkHolderNumberMapper;
    private final ScreeningProperties properties;
    private final int pageSize;

    /** 生产用构造器（Spring 装配；多构造器时必须显式标注，见估值单元同名注释）。 */
    @Autowired
    public ScreenFinancialRedflagUnit(PledgeStatMapper pledgeStatMapper,
                                      ShareFloatMapper shareFloatMapper,
                                      FinaAuditMapper finaAuditMapper,
                                      FinaIndicatorMapper finaIndicatorMapper,
                                      StkHolderNumberMapper stkHolderNumberMapper,
                                      ScreeningProperties properties) {
        this(pledgeStatMapper, shareFloatMapper, finaAuditMapper, finaIndicatorMapper,
                stkHolderNumberMapper, properties, DEFAULT_PAGE_SIZE);
    }

    /** 测试用：可改页大小以验证分页边界。 */
    ScreenFinancialRedflagUnit(PledgeStatMapper pledgeStatMapper,
                               ShareFloatMapper shareFloatMapper,
                               FinaAuditMapper finaAuditMapper,
                               FinaIndicatorMapper finaIndicatorMapper,
                               StkHolderNumberMapper stkHolderNumberMapper,
                               ScreeningProperties properties,
                               int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize 必须为正数（当前 " + pageSize + "）");
        }
        this.pledgeStatMapper = pledgeStatMapper;
        this.shareFloatMapper = shareFloatMapper;
        this.finaAuditMapper = finaAuditMapper;
        this.finaIndicatorMapper = finaIndicatorMapper;
        this.stkHolderNumberMapper = stkHolderNumberMapper;
        this.properties = properties;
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

        List<FactResult> facts = new ArrayList<>(pool.size());
        List<String> codes = pool.tsCodes();
        int pages = 0;
        for (int from = 0; from < codes.size(); from += pageSize) {
            List<String> page = codes.subList(from, Math.min(from + pageSize, codes.size()));
            facts.addAll(computePage(page, tradeDate));
            pages++;
        }
        log.info("[{}] 批量筛查完成 tradeDate={} pool={} facts={} pages={} runId={}",
                unitId(), tradeDate, pool.size(), facts.size(), pages, ctx.runId());
        return new BatchFactResult(facts);
    }

    /** 单页：五个数据源各读一次，按 ts_code 分组后逐标的检查。 */
    private List<FactResult> computePage(List<String> page, String tradeDate) {
        LocalDate trade = DateTimes.parseCompactDate(tradeDate);
        String pledgeSince = DateTimes.formatCompact(trade.minusDays(properties.getPledgeFreshDays()));
        String finaSince = DateTimes.formatCompact(trade.minusDays(properties.getFinaFreshDays()));
        String holderSince = DateTimes.formatCompact(trade.minusDays(properties.getHolderNumFreshDays()));
        String auditSince = DateTimes.formatCompact(trade.minusDays(properties.getAuditFreshDays()));
        String floatSince = DateTimes.formatCompact(trade.minusDays(properties.getFloatFreshDays()));
        String floatFrom = DateTimes.formatCompact(trade.plusDays(1));
        String floatTo = DateTimes.formatCompact(trade.plusDays(properties.getFloatHorizonDays()));

        List<PledgeStatEntity> pledgeRows = pledgeStatMapper.selectWindow(page, pledgeSince, tradeDate);
        List<ShareFloatEntity> floatRows = shareFloatMapper.selectUpcoming(page, floatFrom, floatTo);
        List<FinaAuditEntity> auditRows = finaAuditMapper.selectByCodes(page);
        List<FinaIndicatorEntity> indicatorRows = finaIndicatorMapper.selectWindow(
                page, finaSince, tradeDate);
        List<StkHolderNumberEntity> holderRows = stkHolderNumberMapper.selectWindow(
                page, holderSince, tradeDate);
        Set<String> auditCovered = new HashSet<>(
                finaAuditMapper.selectCodesWithData(page, auditSince));
        Set<String> floatCovered = new HashSet<>(
                shareFloatMapper.selectCodesWithData(page, floatSince));

        Map<String, List<PledgeStatEntity>> pledgeByCode = group(page, pledgeRows,
                PledgeStatEntity::getTsCode);
        Map<String, List<ShareFloatEntity>> floatByCode = group(page, floatRows,
                ShareFloatEntity::getTsCode);
        Map<String, FinaAuditEntity> auditByCode = new LinkedHashMap<>();
        for (FinaAuditEntity row : auditRows) {
            auditByCode.putIfAbsent(row.getTsCode(), row);
        }
        Map<String, List<FinaIndicatorEntity>> finaByCode = group(page, indicatorRows,
                FinaIndicatorEntity::getTsCode);
        Map<String, List<StkHolderNumberEntity>> holderByCode = group(page, holderRows,
                StkHolderNumberEntity::getTsCode);

        List<FactResult> facts = new ArrayList<>(page.size());
        for (String code : page) {
            facts.add(RedFlagFactBuilder.build(new RedFlagFactBuilder.RedFlagInput(
                    code, tradeDate, properties,
                    pledgeByCode.get(code),
                    floatByCode.get(code),
                    auditByCode.get(code),
                    auditCovered.contains(code),
                    finaByCode.get(code),
                    holderByCode.get(code),
                    floatCovered.contains(code))));
        }
        return facts;
    }

    private static <E> Map<String, List<E>> group(List<String> page, List<E> rows,
                                                  java.util.function.Function<E, String> codeOf) {
        Map<String, List<E>> byCode = new LinkedHashMap<>();
        for (String code : page) {
            byCode.put(code, new ArrayList<>(2));
        }
        if (rows != null) {
            for (E row : rows) {
                List<E> bucket = byCode.get(codeOf.apply(row));
                if (bucket != null) {
                    bucket.add(row);
                }
            }
        }
        return byCode;
    }
}
