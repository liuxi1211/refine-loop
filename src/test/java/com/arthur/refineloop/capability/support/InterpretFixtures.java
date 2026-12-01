package com.arthur.refineloop.capability.support;

import com.arthur.refineloop.common.util.JsonUtils;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T14 解读单元（业务速览/财务质量/估值解读）的测试夹具：维表造数 + 合法判断块工厂。
 *
 * <p>维表数据走 {@code JdbcTemplate} 直插（理由同 {@link ValuationFixtures}：夹具只按上游契约
 * 原样写行）；判断块工厂按三个单元各自的 Schema 产出「合法输出」——单测用它驱动 mock LLM
 * 走真实校验链，黄金样本回放设施用它做形状参照。
 */
public final class InterpretFixtures {

    private InterpretFixtures() {
    }

    /* ================================================================ 维表造数 */

    /** 覆写 stock_basic 画像（含行业/地域/市场/上市日，ValuationFixtures.stock 只写 name）。 */
    public static void stockProfile(JdbcTemplate jdbc, String tsCode, String name, String industry,
                                    String area, String market, String listDate) {
        jdbc.update("INSERT OR REPLACE INTO stock_basic (ts_code, name, area, industry, market, "
                        + "list_status, list_date) VALUES (?, ?, ?, ?, ?, 'L', ?)",
                tsCode, name, area, industry, market, listDate);
    }

    /** 一行主营构成（金额元；{@code sales} 可为 null 模拟缺失行）。 */
    public static void mainbzRow(JdbcTemplate jdbc, String tsCode, String endDate,
                                 String item, String bzCode, String salesYuan) {
        jdbc.update("INSERT INTO fina_mainbz (ts_code, end_date, bz_item, bz_code, bz_sales) "
                        + "VALUES (?, ?, ?, ?, ?)", tsCode, endDate, item, bzCode, decimal(salesYuan));
    }

    /** 一行曾用名。 */
    public static void namechange(JdbcTemplate jdbc, String tsCode, String name, String startDate) {
        jdbc.update("INSERT INTO stock_namechange (ts_code, name, start_date) VALUES (?, ?, ?)",
                tsCode, name, startDate);
    }

    /** 一行合并报表资产负债表流动资产/流动负债（金额元）。 */
    public static void balancesheet(JdbcTemplate jdbc, String tsCode, String endDate,
                                    String totalCurAssets, String totalCurLiab) {
        jdbc.update("INSERT INTO balancesheet (ts_code, end_date, report_type, total_cur_assets, total_cur_liab) "
                + "VALUES (?, ?, '1', ?, ?)", tsCode, endDate, decimal(totalCurAssets), decimal(totalCurLiab));
    }

    /** 一行财务指标（质量口径：含毛利率与资产负债率；比率传 % 原始值，可传 null）。 */
    public static void finaIndicatorQuality(JdbcTemplate jdbc, String tsCode, String endDate,
                                            String roe, String orYoy, String dtNetprofitYoy,
                                            String grossprofitMargin, String debtToAssets) {
        jdbc.update("INSERT INTO fina_indicator (ts_code, end_date, roe, or_yoy, dt_netprofit_yoy, "
                        + "grossprofit_margin, debt_to_assets) VALUES (?, ?, ?, ?, ?, ?, ?)",
                tsCode, endDate, decimal(roe), decimal(orYoy), decimal(dtNetprofitYoy),
                decimal(grossprofitMargin), decimal(debtToAssets));
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    /* ================================================================ 判断块工厂 */

    /** 指标叶子（值用 String 传入保证断言末位不抖动，工厂内转 double）。 */
    public static Map<String, Object> used(String metric, String value, String unit) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("metric", metric);
        entry.put("value", Double.valueOf(value));
        entry.put("unit", unit);
        return entry;
    }

    /** 单元6 的合法判断块（结构化摘要形状对齐 Schema）。 */
    public static Map<String, Object> businessBlock(String tsCode, String tradeDate,
                                                    String conclusion, String confidence,
                                                    List<Map<String, Object>> factsUsed) {
        Map<String, Object> block = baseBlock("interpret_business_overview", tsCode, tradeDate,
                "business", conclusion, confidence, factsUsed);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("main_business", "公司主营制造业单一品类产品，收入集中度高");
        List<Map<String, Object>> top3 = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("item", "主要产品");
        first.put("ratio_pct", 80.0);
        top3.add(first);
        summary.put("revenue_structure_top3", top3);
        summary.put("profit_driver", "成本优势");
        block.put("structured_summary", summary);
        return block;
    }

    /** 单元7 的合法判断块（结构化摘要形状对齐详案 6.3 的 fundamental_quality 输入）。 */
    public static Map<String, Object> qualityBlock(String tsCode, String tradeDate,
                                                   String conclusion, String confidence,
                                                   List<Map<String, Object>> factsUsed) {
        Map<String, Object> block = baseBlock("interpret_fundamental_quality", tsCode, tradeDate,
                "fundamental_quality", conclusion, confidence, factsUsed);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("revenue_yoy", 25.0);
        summary.put("dt_netprofit_yoy", 15.0);
        summary.put("roe", 14.0);
        summary.put("grossprofit_margin_trend", "stable");
        summary.put("redflag_items", List.of());
        block.put("structured_summary", summary);
        return block;
    }

    /** 单元8 的合法判断块（估值位置五档 + 口径适配摘要）。 */
    public static Map<String, Object> valuationBlock(String tsCode, String tradeDate,
                                                     String conclusion, String confidence,
                                                     List<Map<String, Object>> factsUsed) {
        Map<String, Object> block = baseBlock("interpret_valuation", tsCode, tradeDate,
                "valuation", conclusion, confidence, factsUsed);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("main_metric", "PE");
        summary.put("position", conclusion);
        summary.put("revaluation_triggers", List.of("盈利预期出现方向性修正"));
        block.put("structured_summary", summary);
        return block;
    }

    private static Map<String, Object> baseBlock(String unitId, String tsCode, String tradeDate,
                                                 String dimension, String conclusion, String confidence,
                                                 List<Map<String, Object>> factsUsed) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("unit_id", unitId);
        block.put("unit_version", "v1.0");
        block.put("stock_code", tsCode);
        block.put("trade_date", tradeDate);
        block.put("dimension", dimension);
        block.put("conclusion", conclusion);
        block.put("confidence", confidence);
        block.put("facts_used", factsUsed);
        block.put("logic_tags", List.of("证据不足以判断"));
        block.put("data_gaps", List.of("无"));
        return block;
    }

    /** 拼一个「报告正文（每个数字带标记）+ 判断块」的合法原始输出。 */
    public static String rawOutput(String reportSection, Map<String, Object> block) {
        return reportSection + "\n```json\n" + JsonUtils.toJson(block) + "\n```\n";
    }

    /** 带一个溯源标记的正文段（不引入其它数字）。 */
    public static String markedReport(String metric, String value, String tail) {
        return "## 结论\n核心指标为 [[" + metric + "|" + value + "]]。" + tail;
    }
}
