package com.arthur.refineloop.capability.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * T13 初筛/红旗计算单元的测试夹具：往真实 SQLite 里造日线、财务、事件类数据。
 *
 * <p>走 {@code JdbcTemplate} 直插的理由同 {@link ValuationFixtures}：夹具只负责
 * 「按上游契约原样写行」，被测的 Mapper 读取路径当黑盒。金额/价格一律 String 传入，
 * 避免 double 字面量在断言末位抖动。
 *
 * <p>单位口径（与 Tushare/镜像表一致）：日线价格为元、{@code amount} 为千元；
 * {@code circ_mv/total_mv} 为万元；财务比率为 %；{@code n_income/n_cashflow_act} 为元。
 */
public final class ScreeningFixtures {

    private ScreeningFixtures() {
    }

    /** 一行日线（全部列可空，除代码与日期）。 */
    public static void dailyBar(JdbcTemplate jdbc, String tsCode, String tradeDate,
                                String open, String high, String low, String close,
                                String preClose, String amountQian) {
        jdbc.update("INSERT INTO daily (ts_code, trade_date, open, high, low, close, pre_close, amount) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                tsCode, tradeDate, decimal(open), decimal(high), decimal(low),
                decimal(close), decimal(preClose), decimal(amountQian));
    }

    /** 一行复权因子。 */
    public static void adjFactor(JdbcTemplate jdbc, String tsCode, String tradeDate, String factor) {
        jdbc.update("INSERT INTO adj_factor (ts_code, trade_date, adj_factor) VALUES (?, ?, ?)",
                tsCode, tradeDate, decimal(factor));
    }

    /**
     * 以固定收盘价/振幅造一段日线：第 i 天 close = base + i×step，high = close + amp，low = close − amp。
     *
     * <p>amount 固定 {@code 100000} 千元（远超流动性阈值，默认不触发该过滤）。
     */
    public static void dailySeries(JdbcTemplate jdbc, String tsCode, List<String> dates,
                                   String baseClose, String step, String amplitude,
                                   String factor) {
        BigDecimal base = new BigDecimal(baseClose);
        BigDecimal delta = new BigDecimal(step);
        List<Object[]> dailyBatch = new ArrayList<>(dates.size());
        List<Object[]> adjBatch = new ArrayList<>(dates.size());
        for (int i = 0; i < dates.size(); i++) {
            BigDecimal close = base.add(delta.multiply(BigDecimal.valueOf(i)));
            BigDecimal high = close.add(new BigDecimal(amplitude));
            BigDecimal low = close.subtract(new BigDecimal(amplitude));
            String pre = i == 0 ? null : base.add(delta.multiply(BigDecimal.valueOf(i - 1L))).toPlainString();
            dailyBatch.add(new Object[]{tsCode, dates.get(i), close.toPlainString(),
                    high.toPlainString(), low.toPlainString(), close.toPlainString(), pre, "100000"});
            if (factor != null) {
                adjBatch.add(new Object[]{tsCode, dates.get(i), decimal(factor)});
            }
        }
        jdbc.batchUpdate("INSERT INTO daily (ts_code, trade_date, open, high, low, close, pre_close, amount) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", dailyBatch);
        if (!adjBatch.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO adj_factor (ts_code, trade_date, adj_factor) VALUES (?, ?, ?)",
                    adjBatch);
        }
    }

    /** 一行指数日线。 */
    public static void indexDaily(JdbcTemplate jdbc, String tsCode, String tradeDate, String close) {
        jdbc.update("INSERT INTO index_daily (ts_code, trade_date, close) VALUES (?, ?, ?)",
                tsCode, tradeDate, decimal(close));
    }

    /** 一行每日指标（供 baseline 的流通市值过滤；{@code circMvWan} 传万元）。 */
    public static void dailyBasic(JdbcTemplate jdbc, String tsCode, String tradeDate, String circMvWan) {
        jdbc.update("INSERT INTO daily_basic (ts_code, trade_date, close, circ_mv) VALUES (?, ?, ?, ?)",
                tsCode, tradeDate, decimal("10.00"), decimal(circMvWan));
    }

    /** 一行财务指标（比率传 % 原始值）。 */
    public static void finaIndicator(JdbcTemplate jdbc, String tsCode, String endDate,
                                     String roe, String orYoy, String dtNetprofitYoy) {
        jdbc.update("INSERT INTO fina_indicator (ts_code, end_date, roe, or_yoy, dt_netprofit_yoy) "
                + "VALUES (?, ?, ?, ?, ?)", tsCode, endDate, decimal(roe), decimal(orYoy),
                decimal(dtNetprofitYoy));
    }

    /** 一行合并报表现金流量（金额元）。 */
    public static void cashflow(JdbcTemplate jdbc, String tsCode, String endDate, String nCashflowAct) {
        jdbc.update("INSERT INTO cashflow (ts_code, end_date, report_type, n_cashflow_act) "
                + "VALUES (?, ?, '1', ?)", tsCode, endDate, decimal(nCashflowAct));
    }

    /** 一行合并报表利润表（金额元）。 */
    public static void income(JdbcTemplate jdbc, String tsCode, String endDate, String nIncome) {
        jdbc.update("INSERT INTO income (ts_code, end_date, report_type, n_income) "
                + "VALUES (?, ?, '1', ?)", tsCode, endDate, decimal(nIncome));
    }

    /** 一行审计意见。 */
    public static void finaAudit(JdbcTemplate jdbc, String tsCode, String endDate,
                                 String annDate, String auditResult) {
        jdbc.update("INSERT INTO fina_audit (ts_code, end_date, ann_date, audit_result) "
                + "VALUES (?, ?, ?, ?)", tsCode, endDate, annDate, auditResult);
    }

    /** 一行质押统计（比例传 %）。 */
    public static void pledgeStat(JdbcTemplate jdbc, String tsCode, String endDate, String pledgeRatio) {
        jdbc.update("INSERT INTO pledge_stat (ts_code, end_date, pledge_ratio) VALUES (?, ?, ?)",
                tsCode, endDate, decimal(pledgeRatio));
    }

    /** 一行解禁（比例传 %）。 */
    public static void shareFloat(JdbcTemplate jdbc, String tsCode, String floatDate, String floatRatio) {
        jdbc.update("INSERT INTO share_float (ts_code, float_date, float_ratio, holder_name) "
                + "VALUES (?, ?, ?, '某股东')", tsCode, floatDate, decimal(floatRatio));
    }

    /** 一行股东户数（户数）。 */
    public static void holderNumber(JdbcTemplate jdbc, String tsCode, String endDate, String holderNum) {
        jdbc.update("INSERT INTO stk_holdernumber (ts_code, end_date, holder_num) VALUES (?, ?, ?)",
                tsCode, endDate, decimal(holderNum));
    }

    /** 一行业绩预告。 */
    public static void forecast(JdbcTemplate jdbc, String tsCode, String endDate, String annDate,
                                String type, String pChangeMin, String pChangeMax) {
        jdbc.update("INSERT INTO forecast (ts_code, end_date, ann_date, type, p_change_min, p_change_max) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                tsCode, endDate, annDate, type, decimal(pChangeMin), decimal(pChangeMax));
    }

    /** 一行业绩快报。 */
    public static void express(JdbcTemplate jdbc, String tsCode, String endDate,
                               String annDate, String yoyNetProfit) {
        jdbc.update("INSERT INTO express (ts_code, end_date, ann_date, yoy_net_profit) "
                + "VALUES (?, ?, ?, ?)", tsCode, endDate, annDate, decimal(yoyNetProfit));
    }

    /** 一行停复牌记录（{@code type}：S 停牌 / R 复牌）。 */
    public static void suspend(JdbcTemplate jdbc, String tsCode, String tradeDate, String type) {
        jdbc.update("INSERT INTO stock_suspend_d (ts_code, trade_date, suspend_type) VALUES (?, ?, ?)",
                tsCode, tradeDate, type);
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }
}
