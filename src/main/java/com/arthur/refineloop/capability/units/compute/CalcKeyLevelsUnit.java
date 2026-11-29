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
import com.arthur.refineloop.data.entity.DailyBarEntity;
import com.arthur.refineloop.data.mapper.DailyMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 关键档位计算单元（能力详案 §9 Spec D 的 compute 端，{@code BATCH} 粒度）。
 *
 * <p><b>职责</b>：对标的池逐标的产出「20 日支撑/阻力 + ATR 止损价 + 波动收缩区间」的
 * 未复权事实，落 {@code unit_fact} 由调用方完成（本类不写库）。
 *
 * <p><b>批量纪律</b>（沿 {@link CalcValuationPercentileUnit}）：一次执行处理整池，
 * 内部按 {@code PAGE_SIZE} 分页读日线并逐页计算，每页数据用完即弃。
 *
 * <p><b>确定性</b>：时间只取 {@code ctx.tradeDate()}，不读 {@code LocalDate.now()}；
 * 同输入必同输出。
 *
 * <p><b>不变量</b>：输出行数 == 池内标的数（缺数据是 {@code MISSING} 事实而不是不输出）；
 * 数据不足表达为 {@code DEGRADED/MISSING} + {@code notes}，不抛异常；
 * 计算口径冻结在 {@code docs/units/calc_key_levels/SPEC.md}，改口径必须升版本。
 */
@Slf4j
@Component
@CapabilityUnit(id = KeyLevelsFactSchema.UNIT_ID, version = KeyLevelsFactSchema.VERSION,
        type = UnitType.COMPUTE, scope = UnitScope.BATCH)
public class CalcKeyLevelsUnit implements ComputeUnit {

    /** 单页标的数：每页最多读 {@code 50 × 约88} 行日线（约 4400 行），毫秒级。 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    private final DailyMapper dailyMapper;
    private final int pageSize;

    /** 生产用构造器（Spring 装配；多构造器时必须显式标注，见估值单元同名注释）。 */
    @Autowired
    public CalcKeyLevelsUnit(DailyMapper dailyMapper) {
        this(dailyMapper, DEFAULT_PAGE_SIZE);
    }

    /** 测试用：可改页大小以验证分页边界。 */
    CalcKeyLevelsUnit(DailyMapper dailyMapper, int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize 必须为正数（当前 " + pageSize + "）");
        }
        this.dailyMapper = dailyMapper;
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

    /** 单页：一次读整页的窗口日线，按 ts_code 分组后逐标的纯函数计算。 */
    private List<FactResult> computePage(List<String> page, String tradeDate, String windowStart) {
        List<DailyBarEntity> rows = dailyMapper.selectWindow(page, windowStart, tradeDate);
        Map<String, List<DailyBarEntity>> rowsByCode = new LinkedHashMap<>();
        for (String code : page) {
            rowsByCode.put(code, new ArrayList<>(KeyLevelsFactSchema.FULL_WINDOW_BARS));
        }
        if (rows != null) {
            for (DailyBarEntity row : rows) {
                List<DailyBarEntity> bucket = rowsByCode.get(row.getTsCode());
                if (bucket != null) {
                    bucket.add(row);
                }
            }
        }
        List<FactResult> facts = new ArrayList<>(page.size());
        rowsByCode.forEach((code, codeRows) ->
                facts.add(KeyLevelsFactBuilder.build(new KeyLevelsFactBuilder.KeyLevelsInput(
                        code, tradeDate, codeRows))));
        return facts;
    }

    /**
     * 窗口起点：交易日往前推 {@code WINDOW_NATURAL_DAYS} 个自然日。
     *
     * <p>自然日减法而非「往前数 60 个交易日」的理由同估值单元：不依赖交易日历回填，
     * 实际覆盖由 {@code window.sample_days} 如实记录。
     */
    static String windowStart(String tradeDate) {
        return DateTimes.formatCompact(
                DateTimes.parseCompactDate(tradeDate).minusDays(KeyLevelsFactSchema.WINDOW_NATURAL_DAYS));
    }
}
