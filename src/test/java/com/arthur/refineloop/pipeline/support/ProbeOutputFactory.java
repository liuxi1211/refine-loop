package com.arthur.refineloop.pipeline.support;

import com.arthur.refineloop.capability.runtime.validation.FactMetrics;
import com.arthur.refineloop.capability.support.ValuationProbeInterpretUnit;
import com.arthur.refineloop.capability.units.compute.ValuationFactSchema;
import com.arthur.refineloop.common.util.JsonUtils;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 探针单元的合法输出工厂：从系统提示词解析标的代码，读该标的当日的估值事实，
 * 生成与 T11 同形状、数值全部带溯源标记的完整主判断输出（供动态 LLM 桩使用）。
 *
 * <p>按 (trade_date, ts_code, unit_id) 取最新事实而不带 run_id：测试库一次只有一个 run，
 * 这样工厂不需要感知运行编号。
 */
public class ProbeOutputFactory {

    private static final Pattern STOCK_CODE =
            Pattern.compile("\"stock_code\"\\s*:\\s*\"([^\"]+)\"");

    private final JdbcTemplate jdbc;
    private final String tradeDate;

    public ProbeOutputFactory(JdbcTemplate jdbc, String tradeDate) {
        this.jdbc = jdbc;
        this.tradeDate = tradeDate;
    }

    /** 从系统提示词生成对应标的的合法输出；解析不到标的代码时返回脏文本（让校验链显式失败）。 */
    public String forSystemPrompt(String systemPrompt) {
        String tsCode = extractStockCode(systemPrompt);
        if (tsCode == null) {
            return "## 结论\n无法解析标的，输出不可用。\n";
        }
        List<String> payloads = jdbc.queryForList(
                "SELECT payload FROM unit_fact WHERE trade_date = ? AND ts_code = ? AND unit_id = ? "
                        + "ORDER BY id DESC LIMIT 1",
                String.class, tradeDate, tsCode, ValuationFactSchema.UNIT_ID);
        if (payloads.isEmpty()) {
            throw new AssertionError("缺少估值事实：" + tsCode);
        }
        return validOutput(tsCode, JsonUtils.parseMap(payloads.get(0)));
    }

    private String extractStockCode(String systemPrompt) {
        if (systemPrompt == null) {
            return null;
        }
        Matcher matcher = STOCK_CODE.matcher(systemPrompt);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** 与 T11 闭环测试同形状：正文数字全部带 [[metric|value]] 标记，判断块为完整主判断。 */
    private String validOutput(String tsCode, Map<String, Object> payload) {
        Map<String, FactMetrics.Metric> metrics = FactMetrics.flatten(payload);
        BigDecimal percentile = metrics.get(ValuationFactSchema.PERCENTILE_PE_TTM).value();
        BigDecimal lossRatio = metrics.get(ValuationFactSchema.LOSS_RATIO).value();
        BigDecimal sampleDays = metrics.get(ValuationFactSchema.SAMPLE_DAYS).value();

        String report = "## 结论\n"
                + "估值处于历史低位，判断为偏低（分位 [[" + path(ValuationFactSchema.PERCENTILE_PE_TTM) + "|"
                + percentile.toPlainString() + "]]）。\n\n"
                + "## 事实底座\n"
                + "- 三年分位 [[" + path(ValuationFactSchema.PERCENTILE_PE_TTM) + "|"
                + percentile.toPlainString() + "]]\n"
                + "- 亏损样本占比 [[" + path(ValuationFactSchema.LOSS_RATIO) + "|"
                + lossRatio.toPlainString() + "]]\n"
                + "- 分位覆盖交易日 [[" + path(ValuationFactSchema.SAMPLE_DAYS) + "|"
                + sampleDays.toPlainString() + "]] 个\n\n"
                + "## 反面证据\n"
                + "低分位也可能来自盈利预期下修：若后续盈利继续下滑，分位会被动抬升，偏低结论失效。\n\n"
                + "## 跟踪要点\n"
                + "关注下期业绩预告方向与行业景气变化，出现盈利预期上修时重估。\n";

        Map<String, Object> block = new LinkedHashMap<>();
        block.put("unit_id", ValuationProbeInterpretUnit.UNIT_ID);
        block.put("unit_version", "v1.0");
        block.put("stock_code", tsCode);
        block.put("trade_date", tradeDate);
        block.put("dimension", "valuation");
        block.put("conclusion", "偏低");
        block.put("confidence", "中");
        block.put("facts_used", List.of(
                factUsage(path(ValuationFactSchema.PERCENTILE_PE_TTM), percentile, "pct"),
                factUsage(path(ValuationFactSchema.LOSS_RATIO), lossRatio, "ratio"),
                factUsage(path(ValuationFactSchema.SAMPLE_DAYS), sampleDays, "交易日")));
        block.put("logic_tags", List.of("估值处于历史低位"));
        block.put("data_gaps", List.of("无"));
        block.put("direction", Map.of("type", "bullish", "horizon_days", 45,
                "target_note", "预期相对基准获取超额收益"));
        Map<String, Object> keyLevels = new LinkedHashMap<>();
        keyLevels.put("support", List.of());
        keyLevels.put("resistance", List.of());
        keyLevels.put("stop_loss", null);
        keyLevels.put("invalidation_condition", "关键价位单元尚未接入，本判断不含价位条件");
        block.put("key_levels", keyLevels);
        block.put("thesis", Map.of("bull_core", "估值分位处于历史低位，向下空间有限",
                "bear_core", "低分位可能反映盈利预期下修", "current_side", "bull", "confidence", "中"));
        block.put("verification_rules", List.of(
                Map.of("rule_type", "direction_fail", "params", Map.of("expire_at", "2027-01-10"),
                        "on_hit", "to_verify"),
                Map.of("rule_type", "logic_invalid",
                        "params", Map.of("watch_tags", List.of("估值处于历史低位")), "on_hit", "to_verify")));
        return report + "\n```json\n" + JsonUtils.toJson(block) + "\n```\n";
    }

    private static String path(String factMetricPath) {
        return "valuation." + factMetricPath;
    }

    private static Map<String, Object> factUsage(String metric, BigDecimal value, String unit) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("metric", metric);
        usage.put("value", value);
        usage.put("unit", unit);
        return usage;
    }
}
