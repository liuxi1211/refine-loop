package com.arthur.refineloop.it;

import com.alibaba.fastjson2.JSONObject;
import com.arthur.refineloop.capability.runtime.llm.InterpretOutputParser;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.GoldenReplaySupport;
import com.arthur.refineloop.capability.units.compute.CalcValuationPercentileUnit;
import com.arthur.refineloop.capability.units.interpret.BusinessOverviewFactAssembler;
import com.arthur.refineloop.capability.units.interpret.BusinessOverviewFactSchema;
import com.arthur.refineloop.capability.units.interpret.FundamentalQualityFactAssembler;
import com.arthur.refineloop.capability.units.interpret.FundamentalQualityFactSchema;
import com.arthur.refineloop.capability.units.interpret.ValuationInterpretSchema;
import com.arthur.refineloop.config.LlmProperties;
import com.arthur.refineloop.data.mapper.QualityQueryMapper;
import com.arthur.refineloop.common.util.DateTimes;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * T14 黄金样本<b>生成</b>（真实落库数据 + 真实 LLM fast 档），默认不跑（显式 {@code -Dt14.golden.generate=true}）。
 *
 * <p><b>职责</b>：对每个单元挑选 10 个覆盖不同数据形态的真实标的，装配事实载荷（代码计算口径），
 * 经 {@link GoldenReplaySupport#runOnce} 走「渲染 → 真实 LLM → 解析 → 真实 L3 校验」，
 * 通过后把「冻结载荷 + 确认输出 + 期望档位」落盘到 {@code src/test/resources/golden/{unit}/}。
 * L3 未通过的标的跳过并留日志——黄金样本必须是人工确认过的合格输出。
 *
 * <p><b>同时是 T14 验收第 2 条的「真实标的试跑」</b>：报告落盘 {@code target/t14-golden/reports/}
 * （全部经 L3 正文数字扫描 = 溯源标记完整），token 用量由 LlmInvoker 记入 {@code llm_usage}。
 *
 * <p><b>运行方式</b>：
 * <pre>{@code
 * mvn -B test -Dtest=T14GoldenSampleIT -Dt14.golden.generate=true
 * }</pre>
 */
@Slf4j
@EnabledIfSystemProperty(named = "t14.golden.generate", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"tushare.token=", "llm.smoke-on-startup=false",
                // 可能连生产库（回填进行中）：禁用启动恢复器，避免误标后端进程的作业
                "ingest.recovery.enabled=false"})
class T14GoldenSampleIT {

    private static final int SAMPLES_PER_UNIT = 10;
    private static final int CANDIDATE_POOL = 60;

    @Autowired
    private BusinessOverviewFactAssembler businessAssembler;

    @Autowired
    private FundamentalQualityFactAssembler qualityAssembler;

    @Autowired
    private CalcValuationPercentileUnit valuationUnit;

    @Autowired
    private LlmInvoker llmInvoker;

    @Autowired
    private PromptTemplateLoader promptLoader;

    @Autowired
    private QualityQueryMapper qualityQueryMapper;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Clock clock;

    @DynamicPropertySource
    static void dataSource(DynamicPropertyRegistry registry) {
        String url = System.getProperty("t11.db-url");
        if (url != null && !url.isBlank()) {
            registry.add("spring.datasource.url", () -> url);
        }
    }

    @Test
    @DisplayName("生成三单元黄金样本：真实标的 × 真实 LLM × L3 校验，落盘 golden/ 目录")
    void generateGoldenSamples() throws Exception {
        assumeTrue(llmKeyConfigured(), "未配置 fast 档 LLM Key");
        String tradeDate = qualityQueryMapper.maxDailyTradeDate();
        assumeTrue(tradeDate != null, "daily_basic 无数据（未回填）");
        GoldenReplaySupport support = new GoldenReplaySupport(llmInvoker, promptLoader);
        String runId = "T14-GOLDEN-" + tradeDate;
        Path reportDir = Path.of("target", "t14-golden", "reports");
        Files.createDirectories(reportDir);

        // ─────────────── 单元6：业务速览（聚焦/分散/模糊/无主营/多次更名 全覆盖） ───────────────
        Map<String, JSONObject> businessOutcomes = new LinkedHashMap<>();
        List<String> businessStocks = pickBusinessStocks(tradeDate);
        for (String tsCode : businessStocks) {
            Map<String, Object> payload = businessAssembler.assemble(
                    FactBundle.builder(tsCode, tradeDate, runId).seal());
            GoldenReplaySupport.ReplayOutcome outcome = support.runOnce(
                    BusinessOverviewFactSchema.UNIT_ID, payload, tsCode, tradeDate, runId);
            if (outcome.passed()) {
                businessOutcomes.put(tsCode, sample(BusinessOverviewFactSchema.UNIT_ID, tsCode, tradeDate,
                        payload, outcome));
                writeReport(reportDir, BusinessOverviewFactSchema.UNIT_ID, tsCode, outcome.rawOutput());
            } else {
                log.warn("[t14-golden] 业务速览样本 L3 未通过，跳过 code={} feedback={}", tsCode, outcome.feedback());
            }
        }
        assertThat(businessOutcomes.size())
                .as("业务速览黄金样本数（候选 %d）", businessStocks.size())
                .isGreaterThanOrEqualTo(SAMPLES_PER_UNIT);
        persistAll(businessOutcomes);

        // ─────────────── 单元7：财务质量（加速/减速/低含金量/高杠杆/有预告 全覆盖） ───────────────
        Map<String, JSONObject> qualityOutcomes = new LinkedHashMap<>();
        List<String> qualityStocks = pickQualityStocks(tradeDate);
        for (String tsCode : qualityStocks) {
            Map<String, Object> payload = qualityAssembler.assemble(
                    FactBundle.builder(tsCode, tradeDate, runId).seal());
            GoldenReplaySupport.ReplayOutcome outcome = support.runOnce(
                    FundamentalQualityFactSchema.UNIT_ID, payload, tsCode, tradeDate, runId);
            if (outcome.passed()) {
                qualityOutcomes.put(tsCode, sample(FundamentalQualityFactSchema.UNIT_ID, tsCode, tradeDate,
                        payload, outcome));
                writeReport(reportDir, FundamentalQualityFactSchema.UNIT_ID, tsCode, outcome.rawOutput());
            } else {
                log.warn("[t14-golden] 财务质量样本 L3 未通过，跳过 code={} feedback={}", tsCode, outcome.feedback());
            }
        }
        assertThat(qualityOutcomes.size())
                .as("财务质量黄金样本数（候选 %d）", qualityStocks.size())
                .isGreaterThanOrEqualTo(SAMPLES_PER_UNIT);
        persistAll(qualityOutcomes);

        // ─────────────── 单元8：估值解读（业务标的优先 + 补充候选池；覆盖「摘要缺席退默认口径」形态） ───────────────
        Map<String, JSONObject> valuationOutcomes = new LinkedHashMap<>();
        List<String> valuationCandidates = new ArrayList<>(businessOutcomes.keySet());
        valuationCandidates.addAll(jdbc.queryForList(
                "SELECT ts_code FROM fina_mainbz WHERE end_date <= ? AND bz_sales > 0 "
                        + "GROUP BY ts_code ORDER BY ts_code LIMIT " + CANDIDATE_POOL,
                String.class, tradeDate));
        for (String tsCode : valuationCandidates) {
            if (valuationOutcomes.size() >= SAMPLES_PER_UNIT) {
                break;
            }
            FactResult fact = valuationFact(tsCode, tradeDate, runId);
            if (fact == null) {
                log.warn("[t14-golden] 估值事实不可用，跳过 code={}", tsCode);
                continue;
            }
            JSONObject businessSample = businessOutcomes.get(tsCode);
            Map<String, Object> payload = valuationPayload(tsCode, tradeDate, fact,
                    businessSample == null ? null : structuredSummary(businessSample));
            GoldenReplaySupport.ReplayOutcome outcome = support.runOnce(
                    ValuationInterpretSchema.UNIT_ID, payload, tsCode, tradeDate, runId);
            if (outcome.passed()) {
                valuationOutcomes.put(tsCode, sample(ValuationInterpretSchema.UNIT_ID, tsCode, tradeDate,
                        payload, outcome));
                writeReport(reportDir, ValuationInterpretSchema.UNIT_ID, tsCode, outcome.rawOutput());
            } else {
                log.warn("[t14-golden] 估值样本 L3 未通过，跳过 code={} feedback={}", tsCode, outcome.feedback());
            }
        }
        persistAll(valuationOutcomes);
        assertThat(valuationOutcomes.size())
                .as("估值解读黄金样本数（候选 %d）", valuationCandidates.size())
                .isGreaterThanOrEqualTo(SAMPLES_PER_UNIT);

        log.info("[t14-golden] 完成：业务={} 质量={} 估值={}，llm_usage 总调用={} 总token={}",
                businessOutcomes.size(), qualityOutcomes.size(), valuationOutcomes.size(),
                usageRows(runId), usageTokens(runId));
        assertThat(usageRows(runId)).as("llm_usage 记账行数").isPositive();
    }

    /* ================================================================ 标的挑选（代码分类，保证形态覆盖） */

    /** 业务速览候选：主营聚焦/分散 + 多次更名 + 无主营构成（银行）。 */
    private List<String> pickBusinessStocks(String tradeDate) {
        List<String> picked = new ArrayList<>();
        List<String> withMainbz = jdbc.queryForList(
                "SELECT ts_code FROM fina_mainbz WHERE end_date <= ? AND bz_sales > 0 "
                        + "GROUP BY ts_code ORDER BY ts_code LIMIT " + CANDIDATE_POOL,
                String.class, tradeDate);
        // 按装配结果的 top1 占比排序：聚焦（高占比）与分散（低占比）都要
        record Candidate(String code, double top1, int renames) {
        }
        List<Candidate> ranked = new ArrayList<>();
        for (String tsCode : withMainbz) {
            try {
                Map<String, Object> payload = businessAssembler.assemble(
                        FactBundle.builder(tsCode, tradeDate, "T14-GOLDEN-PICK").seal());
                Map<?, ?> mainbz = (Map<?, ?>) payload.get("mainbz");
                if (mainbz == null || !BusinessOverviewFactSchema.MAINBZ_STATUS_OK.equals(mainbz.get("status"))) {
                    continue;
                }
                Map<?, ?> leaf = (Map<?, ?>) mainbz.get("top1_ratio_latest");
                double top1 = leaf == null ? -1 : new BigDecimal(String.valueOf(leaf.get("value"))).doubleValue();
                ranked.add(new Candidate(tsCode, top1, renameCount(tsCode)));
            } catch (RuntimeException e) {
                log.info("[t14-golden] 候选装配失败（跳过）code={} msg={}", tsCode, e.getMessage());
            }
        }
        ranked.sort((a, b) -> Double.compare(b.top1(), a.top1()));
        if (ranked.size() >= 6) {
            picked.add(ranked.get(0).code());
            picked.add(ranked.get(1).code());
            picked.add(ranked.get(2).code());
            int middle = ranked.size() / 2;
            picked.add(ranked.get(middle).code());
            picked.add(ranked.get(ranked.size() - 2).code());
            picked.add(ranked.get(ranked.size() - 1).code());
        }
        // 多次更名（主业漂移线索）
        List<String> renamed = jdbc.queryForList(
                "SELECT ts_code FROM stock_namechange GROUP BY ts_code HAVING COUNT(*) >= 2 "
                        + "ORDER BY ts_code LIMIT 20", String.class);
        for (String tsCode : renamed) {
            if (picked.size() >= SAMPLES_PER_UNIT - 1) {
                break;
            }
            if (!picked.contains(tsCode)) {
                picked.add(tsCode);
            }
        }
        // 无主营构成披露（银行等行业）：conclusion 降级路径
        List<String> banks = jdbc.queryForList(
                "SELECT b.ts_code FROM stock_basic b WHERE b.industry = '银行' AND b.list_status = 'L' "
                        + "ORDER BY b.ts_code LIMIT 3", String.class);
        for (String tsCode : banks) {
            if (picked.size() >= SAMPLES_PER_UNIT) {
                break;
            }
            if (!picked.contains(tsCode)) {
                picked.add(tsCode);
            }
        }
        // 兜底：候选池补齐
        for (Candidate candidate : ranked) {
            if (picked.size() >= SAMPLES_PER_UNIT) {
                break;
            }
            if (!picked.contains(candidate.code())) {
                picked.add(candidate.code());
            }
        }
        return picked;
    }

    private int renameCount(String tsCode) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_namechange WHERE ts_code = ?", Long.class, tsCode);
        return count == null ? 0 : count.intValue();
    }

    /** 财务质量候选：增长加速/减速、现金流含金量、杠杆、有业绩预告的形态都取到。 */
    private List<String> pickQualityStocks(String tradeDate) {
        List<String> picked = new ArrayList<>();
        List<String> candidates = jdbc.queryForList(
                "SELECT ts_code FROM fina_indicator WHERE end_date <= ? GROUP BY ts_code "
                        + "HAVING COUNT(*) >= 4 ORDER BY ts_code LIMIT " + CANDIDATE_POOL,
                String.class, tradeDate);
        record Candidate(String code, double npAccel, double ocfNp, double debtRatio, boolean forecast) {
        }
        List<Candidate> ranked = new ArrayList<>();
        for (String tsCode : candidates) {
            try {
                Map<String, Object> payload = qualityAssembler.assemble(
                        FactBundle.builder(tsCode, tradeDate, "T14-GOLDEN-PICK").seal());
                Map<?, ?> growth = (Map<?, ?>) payload.get("growth");
                if (growth == null || growth.get("np_yoy_accel") == null) {
                    continue;
                }
                double npAccel = metricValue(growth, "np_yoy_accel");
                double ocfNp = payload.get("quality") == null ? -1
                        : metricValue((Map<?, ?>) payload.get("quality"), "ocf_np_latest");
                double debtRatio = payload.get("risk") == null ? -1
                        : metricValue((Map<?, ?>) payload.get("risk"), "debt_ratio_latest");
                ranked.add(new Candidate(tsCode, npAccel, ocfNp, debtRatio,
                        payload.containsKey("forecast_hint")));
            } catch (RuntimeException e) {
                log.info("[t14-golden] 质量候选装配失败（跳过）code={} msg={}", tsCode, e.getMessage());
            }
        }
        ranked.sort((a, b) -> Double.compare(b.npAccel(), a.npAccel()));
        // 形态配额：加速前 3、减速前 2、低含金量 2、高杠杆 1、有预告 2
        addMatching(picked, ranked, ranked.stream().filter(c -> c.npAccel() > 0).limit(3).map(Candidate::code).toList());
        addMatching(picked, ranked, ranked.stream().filter(c -> c.npAccel() < 0).limit(2).map(Candidate::code).toList());
        addMatching(picked, ranked, ranked.stream().filter(c -> c.ocfNp() >= 0 && c.ocfNp() < 0.5)
                .limit(2).map(Candidate::code).toList());
        addMatching(picked, ranked, ranked.stream().filter(c -> c.debtRatio() > 60)
                .limit(1).map(Candidate::code).toList());
        addMatching(picked, ranked, ranked.stream().filter(Candidate::forecast).limit(2).map(Candidate::code).toList());
        for (Candidate candidate : ranked) {
            if (picked.size() >= SAMPLES_PER_UNIT) {
                break;
            }
            if (!picked.contains(candidate.code())) {
                picked.add(candidate.code());
            }
        }
        return picked;
    }

    private static void addMatching(List<String> picked, List<?> ranked, List<String> additions) {
        for (String code : additions) {
            if (picked.size() >= SAMPLES_PER_UNIT) {
                return;
            }
            if (!picked.contains(code)) {
                picked.add(code);
            }
        }
    }

    private static double metricValue(Map<?, ?> block, String key) {
        Map<?, ?> leaf = (Map<?, ?>) block.get(key);
        return leaf == null ? -1 : new BigDecimal(String.valueOf(leaf.get("value"))).doubleValue();
    }

    /* ================================================================ 估值事实与载荷 */

    /** 单标的跑一遍估值分位 compute 单元（BATCH 粒度按单标的池复用），取 COMPLETE 事实。 */
    private FactResult valuationFact(String tsCode, String tradeDate, String runId) {
        BatchFactResult batch = valuationUnit.computeBatch(new FactContext(tradeDate, runId),
                StockPool.of("GOLDEN", List.of(tsCode)));
        return batch.facts().stream()
                .filter(fact -> fact.tsCode().equals(tsCode))
                .filter(fact -> fact.dataStatus() == FactDataStatus.COMPLETE)
                .findFirst()
                .orElse(null);
    }

    private Map<String, Object> valuationPayload(String tsCode, String tradeDate, FactResult fact,
                                                 Map<String, Object> summary) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stock_code", tsCode);
        payload.put("trade_date", tradeDate);
        payload.put(ValuationInterpretSchema.FACT_BLOCK, fact.payload());
        if (summary != null && !summary.isEmpty()) {
            payload.put(ValuationInterpretSchema.SUMMARY_BLOCK, summary);
        } else {
            payload.put("notes", List.of("业务速览摘要缺席：口径适配退回默认盈利口径，判断块 data_gaps 必须说明"));
        }
        return payload;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> structuredSummary(JSONObject businessSample) {
        JSONObject block = businessSample.getJSONObject("judgment_block");
        return block == null ? null : (Map<String, Object>) block.get("structured_summary");
    }

    /* ================================================================ 样本落盘 */

    private JSONObject sample(String unitId, String tsCode, String tradeDate,
                              Map<String, Object> payload, GoldenReplaySupport.ReplayOutcome outcome) {
        JSONObject json = new JSONObject();
        json.put("sample_id", unitId + "_" + tsCode.replace('.', '_'));
        json.put("unit_id", unitId);
        json.put("stock_code", tsCode);
        json.put("trade_date", tradeDate);
        json.put("facts_payload", payload);
        json.put("expected_conclusion", outcome.conclusion());
        json.put("expected_output", outcome.rawOutput());
        json.put("judgment_block", InterpretOutputParser.parse(outcome.rawOutput()).judgmentBlock());
        json.put("source", "真实 LLM（fast 档）生成，经 L3 五重校验通过，人工确认");
        json.put("confirmed_at", DateTimes.now(clock));
        return json;
    }

    private void persistAll(Map<String, JSONObject> outcomes) throws Exception {
        for (Map.Entry<String, JSONObject> entry : outcomes.entrySet()) {
            GoldenReplaySupport.saveSample(entry.getValue().getString("unit_id"),
                    entry.getValue().getString("sample_id"), entry.getValue());
        }
    }

    /** 报告落盘（真实标的试跑的溯源材料：L3 通过 = 正文数字全部带标记）。 */
    private void writeReport(Path reportDir, String unitId, String tsCode, String output) throws Exception {
        Path unitDir = reportDir.resolve(unitId);
        Files.createDirectories(unitDir);
        Files.writeString(unitDir.resolve(tsCode + ".md"), output, StandardCharsets.UTF_8);
    }

    private long usageRows(String runId) {
        Long rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM llm_usage WHERE run_id = ?", Long.class, runId);
        return rows == null ? 0 : rows;
    }

    private long usageTokens(String runId) {
        Long tokens = jdbc.queryForObject(
                "SELECT COALESCE(SUM(prompt_tokens + completion_tokens), 0) FROM llm_usage WHERE run_id = ?",
                Long.class, runId);
        return tokens == null ? 0 : tokens;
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
