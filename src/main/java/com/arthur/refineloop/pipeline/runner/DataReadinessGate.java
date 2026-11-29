package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.data.mapper.PipelineReadinessMapper;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.pipeline.dsl.GateResult;
import com.arthur.refineloop.pipeline.dsl.StageGate;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * S0 数据就绪门禁：确认关键行情表当日已接入，且基准/行业指数有线（T12 前置契约④）。
 *
 * <p>只做「有没有」的覆盖度检查；深度质量校验仍属 tushare.quality 质量门。
 * 不达标 → 整线 RETRY_WAIT 延迟重试，超 22:00 截止 → FAILED + 告警日志。
 */
@Slf4j
public class DataReadinessGate implements StageGate {

    private final PipelineReadinessMapper readinessMapper;
    private final TushareLookupMapper lookupMapper;
    private final String benchmarkIndexCode;
    private final List<String> extraIndexCodes;
    private final long minDailyRows;

    public DataReadinessGate(PipelineReadinessMapper readinessMapper,
                             TushareLookupMapper lookupMapper,
                             String benchmarkIndexCode,
                             List<String> extraIndexCodes,
                             long minDailyRows) {
        this.readinessMapper = readinessMapper;
        this.lookupMapper = lookupMapper;
        this.benchmarkIndexCode = benchmarkIndexCode;
        this.extraIndexCodes = extraIndexCodes == null ? List.of() : List.copyOf(extraIndexCodes);
        this.minDailyRows = minDailyRows;
    }

    @Override
    public GateResult check(GateContext context) {
        List<String> reasons = new ArrayList<>();
        if (!isTradeDate(context.tradeDate())) {
            reasons.add("tradeDate=" + context.tradeDate() + " 非开盘交易日");
        }
        checkCount("daily", readinessMapper.countDaily(context.tradeDate()), minDailyRows, reasons);
        checkCount("daily_basic", readinessMapper.countDailyBasic(context.tradeDate()), minDailyRows, reasons);
        checkCount("adj_factor", readinessMapper.countAdjFactor(context.tradeDate()), minDailyRows, reasons);
        checkIndex("benchmark", benchmarkIndexCode, context.tradeDate(), reasons);
        for (String indexCode : extraIndexCodes) {
            checkIndex("industry", indexCode, context.tradeDate(), reasons);
        }
        if (!reasons.isEmpty()) {
            return GateResult.fail(reasons);
        }
        log.info("[pipeline] S0 数据就绪通过 tradeDate={} daily>={} benchmark={}",
                context.tradeDate(), minDailyRows, benchmarkIndexCode);
        return GateResult.pass();
    }

    private boolean isTradeDate(String tradeDate) {
        return !lookupMapper.selectSseOpenTradeDates(tradeDate, tradeDate).isEmpty();
    }

    private void checkCount(String table, long actual, long min, List<String> reasons) {
        if (actual < min) {
            reasons.add(table + " 当日 " + actual + " 行，低于门禁阈值 " + min);
        }
    }

    private void checkIndex(String role, String indexCode, String tradeDate, List<String> reasons) {
        if (readinessMapper.countIndexDaily(tradeDate, indexCode) < 1) {
            reasons.add("index_daily 缺少 " + role + " 指数 " + indexCode + " 当日行情（无法生成可验证判断）");
        }
    }
}
