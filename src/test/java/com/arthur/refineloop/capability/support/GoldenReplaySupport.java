package com.arthur.refineloop.capability.support;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.arthur.refineloop.capability.runtime.llm.InterpretOutputParser;
import com.arthur.refineloop.capability.runtime.llm.LlmCallResult;
import com.arthur.refineloop.capability.runtime.llm.LlmCallSpec;
import com.arthur.refineloop.capability.runtime.llm.LlmException;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.runtime.llm.UnitRawOutput;
import com.arthur.refineloop.capability.runtime.validation.ClasspathTagVocabulary;
import com.arthur.refineloop.capability.runtime.validation.ValidationChain;
import com.arthur.refineloop.capability.runtime.validation.ValidationContext;
import com.arthur.refineloop.capability.runtime.validation.ValidationResult;
import com.arthur.refineloop.capability.runtime.validation.ValidationValidators;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleRegistry;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleSetLoader;
import com.arthur.refineloop.capability.runtime.validation.validators.FactsUsageValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.JudgmentRuleValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.ReportNumberScanner;
import com.arthur.refineloop.capability.runtime.validation.validators.SchemaValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.TagVocabularyValidator;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.common.util.JsonUtils;
import com.arthur.refineloop.common.util.Strings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T14 黄金样本设施（test 范围）：样本落盘/加载 + 「渲染 → 真实 LLM → 解析 → 真实 L3 校验」
 * 的一次回放执行。
 *
 * <p><b>为什么绕过单元的 {@code buildFactsPayload}</b>：三个单元的载荷装配已被各自单测覆盖
 * （真实 SQLite + 真实 Mapper）；黄金回放要锁住的是「prompt + 模型 + L3 链」的输出稳定性，
 * 因此样本冻结的是装配完成后的 {@code facts_payload}——回放不需要数据库，任何环境可复跑。
 *
 * <p><b>回放判定</b>（详案 5.8）：每样本执行 2 次取档位众数；漂移 ≤1 档样本占比 ≥80% 且
 * 无 ≥2 档漂移 / L3 失败为通过。档位序见 {@link #scaleOf(String, String)}。
 */
public final class GoldenReplaySupport {

    /** 黄金样本在 test classpath 的根目录。 */
    public static final String GOLDEN_ROOT = "golden";

    /** 单样本的回放执行次数（详案 5.8：取档位众数以吸收供应商非确定性）。 */
    public static final int REPLAY_TIMES = 2;

    /** 首次调用时回喂变量的占位值（与 AbstractInterpretUnit 同口径）。 */
    private static final String NO_FEEDBACK = "无";
    private static final String USER_PROMPT =
            "请严格按系统提示输出：先给 Markdown 报告正文，末尾给且只给一个 ```json 判断块。";
    /** 与 AbstractInterpretUnit 相同的重试预算（1 + 2 次）。 */
    private static final int MAX_ATTEMPTS = 3;

    private final LlmInvoker llmInvoker;
    private final PromptTemplateLoader promptLoader;
    private final ValidationChain chain;

    public GoldenReplaySupport(LlmInvoker llmInvoker, PromptTemplateLoader promptLoader) {
        this.llmInvoker = llmInvoker;
        this.promptLoader = promptLoader;
        this.chain = new ValidationChain(new ValidationValidators(
                new SchemaValidator(),
                new FactsUsageValidator(),
                new TagVocabularyValidator(new ClasspathTagVocabulary()),
                new JudgmentRuleValidator(new JudgmentRuleSetLoader(),
                        new JudgmentRuleRegistry(List.of())),
                new ReportNumberScanner()));
    }

    /* ================================================================ 单次回放执行 */

    /** 一次「重试循环」的产出：L3 通过与否 + 冻结的原始输出（供样本落盘）。 */
    public record ReplayOutcome(boolean passed, String conclusion, String rawOutput, String feedback) {
    }

    /**
     * 对一个冻结载荷执行完整回放循环（渲染 → LLM → 解析 → L3 → 带错重试 ≤2）。
     *
     * @param unitId    单元 id（prompt/schema/rules 资源定位）
     * @param payload   冻结的事实载荷
     * @param stockCode 标的（身份硬比对来源）
     * @param tradeDate 交易日（身份硬比对来源）
     * @param runId     用量记账的 run 号
     */
    public ReplayOutcome runOnce(String unitId, Map<String, Object> payload,
                                 String stockCode, String tradeDate, String runId) {
        String template = promptLoader.load(unitId, "v1");
        String feedback = NO_FEEDBACK;
        String lastRaw = null;
        String lastFeedback = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("facts_json", JsonUtils.toPrettyJson(payload));
            variables.put("validation_feedback", feedback);
            String prompt = promptLoader.render(template, variables);
            LlmCallResult call;
            try {
                call = llmInvoker.invoke(
                        LlmCallSpec.of("fast", unitId, runId, prompt, USER_PROMPT));
            } catch (LlmException e) {
                // 服务端瞬时超时/限流：计入尝试预算，同等反馈重试；预算耗尽按回放失败处理
                lastFeedback = "LLM 调用失败（第 " + (attempt + 1) + " 次）：" + e.getMessage();
                continue;
            }
            UnitRawOutput raw = InterpretOutputParser.parse(call.content());
            lastRaw = call.content();
            ValidationResult result = chain.validate(new ValidationContext(
                    FactBundle.builder(stockCode, tradeDate, runId).seal(),
                    payload, raw.judgmentBlock(), raw.reportMd(), raw.judgmentParseError(),
                    unitId, "v1.0", unitId + "-v1.json"));
            if (result.passed()) {
                Object conclusion = raw.judgmentBlock().get("conclusion");
                return new ReplayOutcome(true, conclusion == null ? null : String.valueOf(conclusion),
                        lastRaw, null);
            }
            feedback = result.feedback();
            lastFeedback = feedback;
        }
        return new ReplayOutcome(false, null, lastRaw, lastFeedback);
    }

    /* ================================================================ 样本落盘与加载 */

    /** 把一个样本写入 {@code src/test/resources/golden/{unitId}/{sampleId}.json}。 */
    public static void saveSample(String unitId, String sampleId, JSONObject sample) throws IOException {
        Path directory = Path.of("src", "test", "resources", GOLDEN_ROOT, unitId);
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(sampleId + ".json"),
                JsonUtils.toPrettyJson(sample), StandardCharsets.UTF_8);
    }

    /** 读取某单元的全部黄金样本（按文件名升序；test 资源以工程源目录为准，便于生成后即读）。 */
    public static List<JSONObject> loadSamples(String unitId) throws IOException {
        Path dir = Path.of("src", "test", "resources", GOLDEN_ROOT, unitId);
        if (!Files.isDirectory(dir)) {
            throw new IOException("黄金样本目录缺失：" + dir);
        }
        List<JSONObject> samples = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.filter(name -> name.getFileName().toString().endsWith(".json")).sorted().forEach(path -> {
                try {
                    samples.add(JsonUtils.parseObject(Files.readString(path, StandardCharsets.UTF_8)));
                } catch (IOException e) {
                    throw new IllegalStateException("读取黄金样本失败：" + path, e);
                }
            });
        }
        if (samples.isEmpty()) {
            throw new IOException("黄金样本目录为空：golden/" + unitId);
        }
        return samples;
    }

    /* ================================================================ 档位漂移 */

    /** 五档结论的序（漂移 = |序差|）；越界结论返回 -1（当回放失败处理）。 */
    public static int scaleOf(String dimension, String conclusion) {
        List<String> scale = switch (dimension) {
            case "business" -> List.of("清晰", "较清晰", "一般", "较模糊", "无法判断");
            case "fundamental_quality" -> List.of("优", "良", "中", "弱", "差");
            case "valuation" -> List.of("明显偏低", "偏低", "合理", "偏高", "明显偏高");
            default -> null;
        };
        if (scale == null || Strings.isBlank(conclusion)) {
            return -1;
        }
        return scale.indexOf(conclusion);
    }

    /** 档位漂移档数；任一侧越界（含 L3 失败无结论）返回大值 99（≥2 档判失败）。 */
    public static int drift(String dimension, String expected, String actual) {
        int expectedIndex = scaleOf(dimension, expected);
        int actualIndex = scaleOf(dimension, actual);
        if (expectedIndex < 0 || actualIndex < 0) {
            return 99;
        }
        return Math.abs(expectedIndex - actualIndex);
    }

    /** 从样本 JSON 取字段的小工具（缺键即配置错误）。 */
    public static String requireField(JSONObject sample, String key) {
        String value = sample.getString(key);
        if (Strings.isBlank(value)) {
            throw new IllegalStateException("黄金样本缺少字段 " + key + "：" + sample.getString("sample_id"));
        }
        return value;
    }

    /** 防御性引用：JSONArray → List<Map>（载荷嵌套用）。 */
    public static List<Map<String, Object>> arrayOfMaps(JSONArray array) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (array == null) {
            return result;
        }
        for (int i = 0; i < array.size(); i++) {
            result.add(array.getJSONObject(i));
        }
        return result;
    }
}
