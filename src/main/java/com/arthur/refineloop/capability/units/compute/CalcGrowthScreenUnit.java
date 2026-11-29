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
import com.arthur.refineloop.config.ScoringProperties;
import com.arthur.refineloop.data.entity.CashflowEntity;
import com.arthur.refineloop.data.entity.ExpressEntity;
import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import com.arthur.refineloop.data.entity.ForecastEntity;
import com.arthur.refineloop.data.entity.IncomeEntity;
import com.arthur.refineloop.data.mapper.CashflowMapper;
import com.arthur.refineloop.data.mapper.ExpressMapper;
import com.arthur.refineloop.data.mapper.FinaIndicatorMapper;
import com.arthur.refineloop.data.mapper.ForecastMapper;
import com.arthur.refineloop.data.mapper.IncomeMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 成长筛选计算单元（能力详案 7.2 成长因子的 compute 端，{@code BATCH} 粒度）。
 *
 * <p><b>职责</b>：对标的池逐标的产出「营收/扣非同比 + 增长加速度 + 盈利质量（OCF/净利）+
 * ROE + 合成成长分 + 最新业绩披露提示」的结构化事实。
 *
 * <p><b>批量纪律</b>（沿估值单元）：一次执行处理整池，内部分页读报告期窗口数据。
 *
 * <p><b>确定性</b>：时间只取 {@code ctx.tradeDate()}；同输入必同输出；不写库。
 */
@Slf4j
@Component
@CapabilityUnit(id = GrowthFactSchema.UNIT_ID, version = GrowthFactSchema.VERSION,
        type = UnitType.COMPUTE, scope = UnitScope.BATCH)
public class CalcGrowthScreenUnit implements ComputeUnit {

    /** 单页标的数（财务数据行稀疏，页可稍大；仍沿 50 的批量纪律）。 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    private final FinaIndicatorMapper finaIndicatorMapper;
    private final CashflowMapper cashflowMapper;
    private final IncomeMapper incomeMapper;
    private final ForecastMapper forecastMapper;
    private final ExpressMapper expressMapper;
    private final ScoringProperties scoringProperties;
    private final int pageSize;

    /** 生产用构造器（Spring 装配；多构造器时必须显式标注，见估值单元同名注释）。 */
    @Autowired
    public CalcGrowthScreenUnit(FinaIndicatorMapper finaIndicatorMapper,
                                CashflowMapper cashflowMapper,
                                IncomeMapper incomeMapper,
                                ForecastMapper forecastMapper,
                                ExpressMapper expressMapper,
                                ScoringProperties scoringProperties) {
        this(finaIndicatorMapper, cashflowMapper, incomeMapper, forecastMapper, expressMapper,
                scoringProperties, DEFAULT_PAGE_SIZE);
    }

    /** 测试用：可改页大小以验证分页边界。 */
    CalcGrowthScreenUnit(FinaIndicatorMapper finaIndicatorMapper,
                         CashflowMapper cashflowMapper,
                         IncomeMapper incomeMapper,
                         ForecastMapper forecastMapper,
                         ExpressMapper expressMapper,
                         ScoringProperties scoringProperties,
                         int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize 必须为正数（当前 " + pageSize + "）");
        }
        this.finaIndicatorMapper = finaIndicatorMapper;
        this.cashflowMapper = cashflowMapper;
        this.incomeMapper = incomeMapper;
        this.forecastMapper = forecastMapper;
        this.expressMapper = expressMapper;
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
        String windowStart = windowStart(tradeDate);

        List<FactResult> facts = new ArrayList<>(pool.size());
        List<String> codes = pool.tsCodes();
        int pages = 0;
        for (int from = 0; from < codes.size(); from += pageSize) {
            List<String> page = codes.subList(from, Math.min(from + pageSize, codes.size()));
            facts.addAll(computePage(page, tradeDate, windowStart));
            pages++;
        }
        log.info("[{}] 批量计算完成 tradeDate={} pool={} facts={} pages={} runId={}",
                unitId(), tradeDate, pool.size(), facts.size(), pages, ctx.runId());
        return new BatchFactResult(facts);
    }

    /** 单页：财务/现金流/利润/披露各读一次，按 ts_code 分组后逐标的组装。 */
    private List<FactResult> computePage(List<String> page, String tradeDate, String windowStart) {
        List<FinaIndicatorEntity> indicatorRows =
                finaIndicatorMapper.selectWindow(page, windowStart, tradeDate);
        List<CashflowEntity> cashflowRows = cashflowMapper.selectWindow(page, windowStart, tradeDate);
        List<IncomeEntity> incomeRows = incomeMapper.selectWindow(page, windowStart, tradeDate);
        List<ForecastEntity> forecastRows = forecastMapper.selectByCodes(page);
        List<ExpressEntity> expressRows = expressMapper.selectByCodes(page);

        Map<String, List<FinaIndicatorEntity>> indicatorsByCode = groupByCode(page, indicatorRows,
                r -> r.getTsCode());
        Map<String, List<CashflowEntity>> cashflowByCode = groupByCode(page, cashflowRows,
                r -> r.getTsCode());
        Map<String, List<IncomeEntity>> incomeByCode = groupByCode(page, incomeRows,
                r -> r.getTsCode());

        List<FactResult> facts = new ArrayList<>(page.size());
        for (String code : page) {
            List<FinaIndicatorEntity> indicators = tail(indicatorsByCode.get(code),
                    GrowthFactSchema.RECENT_PERIODS);
            facts.add(GrowthFactBuilder.build(new GrowthFactBuilder.GrowthInput(
                    code, tradeDate, indicators,
                    cashflowByCode.get(code), incomeByCode.get(code),
                    firstOf(forecastRows, code), firstOf(expressRows, code),
                    scoringProperties)));
        }
        return facts;
    }

    // ================================================================ 工具

    private static <E> Map<String, List<E>> groupByCode(List<String> page, List<E> rows,
                                                        java.util.function.Function<E, String> codeOf) {
        Map<String, List<E>> byCode = new LinkedHashMap<>();
        for (String code : page) {
            byCode.put(code, new ArrayList<>(4));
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

    /** 取每只标的的最新披露行（各 Mapper 已按降序返回，首行即最新）。 */
    private static <E> E firstOf(List<E> rows, String code) {
        // 降序列表中该 code 的首行即最新；行实体由调用方保证含 code，这里借 Map 分组太重，
        // 直接线性找（单页 ≤50 组 × 行数少，成本可忽略）
        for (E row : rows) {
            if (matchesCode(row, code)) {
                return row;
            }
        }
        return null;
    }

    private static boolean matchesCode(Object row, String code) {
        if (row instanceof ForecastEntity forecast) {
            return code.equals(forecast.getTsCode());
        }
        if (row instanceof ExpressEntity express) {
            return code.equals(express.getTsCode());
        }
        return false;
    }

    private static <E> List<E> tail(List<E> values, int count) {
        if (values == null) {
            return List.of();
        }
        return values.size() <= count ? values : values.subList(values.size() - count, values.size());
    }

    /** 报告期窗口起点：交易日往前推 {@code WINDOW_NATURAL_DAYS} 个自然日（约 8 个季度）。 */
    static String windowStart(String tradeDate) {
        return DateTimes.formatCompact(
                DateTimes.parseCompactDate(tradeDate).minusDays(GrowthFactSchema.WINDOW_NATURAL_DAYS));
    }
}
