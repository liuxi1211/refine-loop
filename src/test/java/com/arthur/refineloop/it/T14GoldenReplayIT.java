package com.arthur.refineloop.it;

import com.alibaba.fastjson2.JSONObject;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.support.GoldenReplaySupport;
import com.arthur.refineloop.config.LlmProperties;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * T14 黄金样本<b>回放验收</b>（真实 LLM fast 档），默认不跑（显式 {@code -Dt14.golden.replay=true}）。
 *
 * <p><b>判定口径</b>（能力详案 5.8 / 《开发任务计划》T14 验收第 1 条）：
 * <ul>
 *   <li>每样本执行 {@value GoldenReplaySupport#REPLAY_TIMES} 次，结论档位取众数；</li>
 *   <li>漂移 ≤1 档的样本占比 ≥80%；</li>
 *   <li>任一样本漂移 ≥2 档、或回放中 L3 失败（含降级）→ 回归失败（禁止上线）。</li>
 * </ul>
 * 「无事实外指标、无越界标签」由每次回放内的 L3 五重校验链强制——回放能出结论即代表通过。
 *
 * <p><b>运行方式</b>：{@code mvn -B test -Dtest=T14GoldenReplayIT -Dt14.golden.replay=true}
 */
@Slf4j
@EnabledIfSystemProperty(named = "t14.golden.replay", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"tushare.token=", "llm.smoke-on-startup=false",
                "ingest.recovery.enabled=false"})
class T14GoldenReplayIT {

    /** 通过线：漂移 ≤1 档的样本占比下限（详案 5.8）。 */
    private static final double PASS_RATIO = 0.80;

    @Autowired
    private LlmInvoker llmInvoker;

    @Autowired
    private PromptTemplateLoader promptLoader;

    @Autowired
    private LlmProperties llmProperties;

    @DynamicPropertySource
    static void dataSource(DynamicPropertyRegistry registry) {
        String url = System.getProperty("t11.db-url");
        if (url != null && !url.isBlank()) {
            registry.add("spring.datasource.url", () -> url);
        }
    }

    @Test
    @DisplayName("回放三单元全部黄金样本：每样本 2 次取众数，漂移 ≤1 档占比 ≥80%，无 ≥2 档")
    void replaysAllGoldenSamples() throws Exception {
        assumeTrue(llmKeyConfigured(), "未配置 fast 档 LLM Key");
        GoldenReplaySupport support = new GoldenReplaySupport(llmInvoker, promptLoader);

        String runId = "T14-REPLAY-" + System.currentTimeMillis();
        List<String> failures = new ArrayList<>();
        for (String unitId : List.of("interpret_business_overview",
                "interpret_fundamental_quality", "interpret_valuation")) {
            failures.addAll(replayUnit(support, unitId, runId));
        }
        assertThat(failures).as("黄金样本回放失败清单").isEmpty();
    }

    /** 回放一个单元的全部样本，返回失败描述（空 = 通过）。 */
    private List<String> replayUnit(GoldenReplaySupport support, String unitId, String runId)
            throws Exception {
        List<JSONObject> samples = GoldenReplaySupport.loadSamples(unitId);
        String dimension = samples.get(0).getJSONObject("judgment_block").getString("dimension");
        List<String> failures = new ArrayList<>();
        int withinOne = 0;
        log.info("[t14-replay] {} 开始：样本数={}（每样本 {} 次）", unitId, samples.size(),
                GoldenReplaySupport.REPLAY_TIMES);
        for (JSONObject sample : samples) {
            String sampleId = GoldenReplaySupport.requireField(sample, "sample_id");
            String stockCode = GoldenReplaySupport.requireField(sample, "stock_code");
            String tradeDate = GoldenReplaySupport.requireField(sample, "trade_date");
            String expected = GoldenReplaySupport.requireField(sample, "expected_conclusion");
            Map<String, Object> payload = sample.getJSONObject("facts_payload");

            // 每样本执行 N 次，取档位众数（详案 5.8，吸收供应商非确定性）
            Map<String, Integer> votes = new LinkedHashMap<>();
            for (int i = 0; i < GoldenReplaySupport.REPLAY_TIMES; i++) {
                GoldenReplaySupport.ReplayOutcome outcome = support.runOnce(
                        unitId, payload, stockCode, tradeDate, runId);
                String conclusion = outcome.conclusion();
                votes.merge(conclusion == null ? "<L3失败>" : conclusion, 1, Integer::sum);
            }
            String mode = votes.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .map(Map.Entry::getKey).findFirst().orElseThrow();
            int drift = GoldenReplaySupport.drift(dimension, expected, mode);
            // Java 21 兼容：`case int value ->` 是 Java 23 预览语法，改用 default 绑定同一语义
            String driftText = switch (Math.min(drift, 99)) {
                case 99 -> "99(L3失败)";
                default -> String.valueOf(Math.min(drift, 99));
            };
            if (drift >= 2) {
                failures.add("%s/%s 期望[%s] 回放众数[%s] 漂移%s档 票型%s".formatted(
                        unitId, sampleId, expected, mode, driftText, votes));
            } else {
                withinOne++;
            }
            log.info("[t14-replay] {}/{} 期望[{}] 众数[{}] 漂移={} 票型={}",
                    unitId, sampleId, expected, mode, drift >= 99 ? "L3失败" : drift, votes);
        }
        double ratio = samples.isEmpty() ? 0 : (double) withinOne / samples.size();
        log.info("[t14-replay] {} 完成：{} 个样本，漂移≤1档占比={}", unitId, samples.size(), ratio);
        if (ratio < PASS_RATIO) {
            failures.add("%s 漂移≤1档占比 %.2f 低于 %.2f".formatted(unitId, ratio, PASS_RATIO));
        }
        return failures;
    }

    private boolean llmKeyConfigured() {
        LlmProperties.Profile profile = llmProperties.profile("fast");
        if (profile == null || profile.getProvider() == null) {
            return false;
        }
        LlmProperties.Provider provider = llmProperties.getProviders().get(profile.getProvider());
        return provider != null && provider.getApiKey() != null && !provider.getApiKey().isBlank();
    }
}
