package com.arthur.refineloop.it;

import com.arthur.refineloop.capability.runtime.FactStore;
import com.arthur.refineloop.capability.runtime.TradingDayCalendar;
import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.capability.runtime.llm.LlmInvoker;
import com.arthur.refineloop.capability.runtime.llm.LlmUsageStore;
import com.arthur.refineloop.capability.runtime.llm.PromptTemplateLoader;
import com.arthur.refineloop.capability.runtime.validation.ClasspathTagVocabulary;
import com.arthur.refineloop.capability.runtime.validation.ValidationChain;
import com.arthur.refineloop.capability.runtime.validation.ValidationValidators;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleRegistry;
import com.arthur.refineloop.capability.runtime.validation.rule.JudgmentRuleSetLoader;
import com.arthur.refineloop.capability.runtime.validation.validators.FactsUsageValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.JudgmentRuleValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.ReportNumberScanner;
import com.arthur.refineloop.capability.runtime.validation.validators.SchemaValidator;
import com.arthur.refineloop.capability.runtime.validation.validators.TagVocabularyValidator;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.support.StubScreenUnit;
import com.arthur.refineloop.capability.support.ValuationFixtures;
import com.arthur.refineloop.capability.support.ValuationProbeInterpretUnit;
import com.arthur.refineloop.capability.units.compute.CalcValuationPercentileUnit;
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.common.util.JsonUtils;
import com.arthur.refineloop.config.JudgmentProperties;
import com.arthur.refineloop.config.LlmProperties;
import com.arthur.refineloop.config.PipelineProperties;
import com.arthur.refineloop.data.entity.PipelineRunEntity;
import com.arthur.refineloop.data.entity.PipelineRunItemEntity;
import com.arthur.refineloop.data.entity.PipelineTriggerEntity;
import com.arthur.refineloop.data.mapper.DailyBasicMapper;
import com.arthur.refineloop.data.mapper.JudgmentMapper;
import com.arthur.refineloop.data.mapper.JudgmentUnitRefMapper;
import com.arthur.refineloop.data.mapper.LlmUsageMapper;
import com.arthur.refineloop.data.mapper.PipelineReadinessMapper;
import com.arthur.refineloop.data.mapper.PipelineRunItemMapper;
import com.arthur.refineloop.data.mapper.PipelineRunMapper;
import com.arthur.refineloop.data.mapper.PipelineTriggerMapper;
import com.arthur.refineloop.data.mapper.ReportMapper;
import com.arthur.refineloop.data.mapper.SwIndustryMemberMapper;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.data.mapper.UnitFactMapper;
import com.arthur.refineloop.judgment.BenchmarkResolver;
import com.arthur.refineloop.judgment.JudgmentArchiveContextResolver;
import com.arthur.refineloop.judgment.JudgmentArchiveService;
import com.arthur.refineloop.judgment.JudgmentIdGenerator;
import com.arthur.refineloop.judgment.JudgmentPayloadAssembler;
import com.arthur.refineloop.judgment.JudgmentReferenceChecker;
import com.arthur.refineloop.pipeline.dsl.Pipeline;
import com.arthur.refineloop.pipeline.dsl.PipelineDefinition;
import com.arthur.refineloop.pipeline.dsl.PipelineValidator;
import com.arthur.refineloop.pipeline.dsl.PoolRef;
import com.arthur.refineloop.pipeline.dsl.StageAction;
import com.arthur.refineloop.pipeline.dsl.StageUnitSpec;
import com.arthur.refineloop.pipeline.run.PipelineRecovery;
import com.arthur.refineloop.pipeline.run.PipelineRunItemStore;
import com.arthur.refineloop.pipeline.run.PipelineRunStore;
import com.arthur.refineloop.pipeline.run.RunIdGenerator;
import com.arthur.refineloop.pipeline.run.RunItemStatus;
import com.arthur.refineloop.pipeline.run.RunStatus;
import com.arthur.refineloop.pipeline.runner.DataReadinessGate;
import com.arthur.refineloop.pipeline.runner.JudgmentEmitService;
import com.arthur.refineloop.pipeline.runner.PerStockExecutor;
import com.arthur.refineloop.pipeline.runner.PipelineRegistry;
import com.arthur.refineloop.pipeline.runner.PipelineRunner;
import com.arthur.refineloop.pipeline.runner.PoolManager;
import com.arthur.refineloop.pipeline.support.DynamicChatClientProvider;
import com.arthur.refineloop.pipeline.support.ProbeOutputFactory;
import com.arthur.refineloop.pipeline.trigger.PipelineTriggerPoller;
import com.arthur.refineloop.pipeline.trigger.PipelineTriggerStore;
import com.arthur.refineloop.pipeline.trigger.TriggerType;
import com.arthur.refineloop.support.MutableClock;
import com.arthur.refineloop.support.SchemaTestSupport;
import com.arthur.refineloop.support.TradingDays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T12 流水线引擎集成测试：用真实单元（calc_valuation_percentile + 探针 interpret）+
 * 测试 screen 单元拼一条 S0→S5 流水线（模型网关用动态桩替换），覆盖验收①②③。
 */
@DisplayName("T12 流水线引擎：S0→S5 全阶段、互斥、断点恢复、RETRY_WAIT")
class T12PipelineEngineIntegrationTest {

    private static final String TRADE_DATE = "20261126";
    private static final String LOW_CODE = "600001.SH";
    private static final String MID_CODE = "600002.SH";
    private static final String HIGH_CODE = "600003.SH";
    private static final String INDUSTRY = "801780.SI";
    private static final String BENCHMARK = "000300.SH";

    /** 主链路用时钟：交易日 14:00（早于 22:00 截止）。 */
    private static final MutableClock CLOCK = MutableClock.at("2026-11-26T06:00:00Z");

    private JdbcTemplate jdbc;
    private UnitRegistry unitRegistry;
    private FactStore factStore;
    private PipelineRunStore runStore;
    private PipelineRunItemStore itemStore;
    private PipelineTriggerStore triggerStore;
    private PipelineRegistry pipelineRegistry;
    private PipelineRunner runner;
    private PipelineRecovery recovery;
    private PoolManager poolManager;

    @BeforeEach
    void setUp() {
        jdbc = SchemaTestSupport.newJdbcTemplate();
        seedData();

        unitRegistry = new UnitRegistry();
        unitRegistry.register(new CalcValuationPercentileUnit(
                mapper(DailyBasicMapper.class), mapper(SwIndustryMemberMapper.class)));
        unitRegistry.register(new StubScreenUnit(Set.of(LOW_CODE, MID_CODE)));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        TransactionTemplate transactionTemplate =
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        factStore = new FactStore(mapper(UnitFactMapper.class), transactionTemplate, CLOCK);
        DynamicChatClientProvider chatClient = new DynamicChatClientProvider(
                new ProbeOutputFactory(jdbc, TRADE_DATE)::forSystemPrompt);
        unitRegistry.register(new ValuationProbeInterpretUnit(
                llmInvoker(chatClient, executor), new PromptTemplateLoader(),
                validationChain(), calendar()));

        RunIdGenerator idGenerator = new RunIdGenerator(mapper(PipelineRunMapper.class));
        runStore = new PipelineRunStore(mapper(PipelineRunMapper.class), idGenerator, CLOCK);
        itemStore = new PipelineRunItemStore(mapper(PipelineRunItemMapper.class), CLOCK);
        triggerStore = new PipelineTriggerStore(mapper(PipelineTriggerMapper.class), CLOCK);
        poolManager = new PoolManager(mapper(TushareLookupMapper.class));
        PipelineProperties properties = new PipelineProperties();

        JudgmentEmitService emitService = new JudgmentEmitService(
                mapper(ReportMapper.class), archiveService(transactionTemplate), CLOCK);
        PerStockExecutor perStockExecutor = new PerStockExecutor(
                unitRegistry, factStore, itemStore, emitService, properties.getPerStockConcurrency());
        pipelineRegistry = new PipelineRegistry(new PipelineValidator(unitRegistry));
        runner = new PipelineRunner(pipelineRegistry, unitRegistry, runStore, itemStore, triggerStore,
                factStore, poolManager, perStockExecutor, properties, CLOCK);
        recovery = new PipelineRecovery(runStore, CLOCK);
    }

    @Test
    @DisplayName("验收①：S0→S5 全阶段跑通，池收缩、事实、判断、报告、run_item 全部落库")
    void runsFullPipelineThroughAllStages() {
        pipelineRegistry.register(fullDefinition());
        PipelineRunEntity run = runStore.create("P1", TRADE_DATE, TriggerType.MANUAL, 3);

        runner.executeSync(run.getRunId());

        PipelineRunEntity finished = runStore.requireByRunId(run.getRunId());
        assertThat(finished.getStatus()).isEqualTo(RunStatus.SUCCESS.name());

        // 池收缩：全市场 3 → S1 初筛留 2（HIGH 未通过）→ S2 不再收缩
        Map<String, Object> poolMeta = JsonUtils.parseMap(finished.getPoolMeta());
        assertThat(poolMeta).containsKeys("S1", "S2", "S3", "S4", "S5");
        assertThat(JsonUtils.parseMap(JsonUtils.toJson(poolMeta.get("S1"))))
                .containsEntry("in", 3).containsEntry("kept", 2);

        // 事实按 run 追加：S1 screen 3 + 估值 3 = 6（S2 对同标的重跑同单元，同内容幂等 no-op；
        // S5 估值重算同理）
        assertThat(count("unit_fact")).isEqualTo(6);

        // S4 emitJudgment：2 只标的各冻结一份正常判断（payload 无降级标记）+ 一条 READY 报告占位
        assertThat(count("judgment")).isEqualTo(2);
        assertThat(count("judgment WHERE payload LIKE '%\"degraded\":true%'")).isZero();
        assertThat(count("report WHERE status = 'READY'")).isEqualTo(2);

        // run_item：全部 DONE；per-stock 阶段只写进入标的（S3 = 2 只）
        List<PipelineRunItemEntity> items = itemStore.findByRunId(run.getRunId());
        assertThat(items).extracting(PipelineRunItemEntity::getStatus).containsOnly("DONE");
        assertThat(items.stream().filter(item -> "S3".equals(item.getStage()))).hasSize(2);

        // 计数器与 LLM 用量（S3 + S4 各 2 只）
        assertThat(finished.getItemSuccess()).isEqualTo(11);
        assertThat(count("llm_usage")).isEqualTo(4);
    }

    @Test
    @DisplayName("验收③：同流水线 RUNNING 期间二次触发被拒（5001）")
    void rejectsDuplicateTriggerWhileRunning() {
        pipelineRegistry.register(fullDefinition());
        runStore.create("P1", TRADE_DATE, TriggerType.MANUAL, 3);

        assertThatThrownBy(() -> runner.trigger("P1", TRADE_DATE, TriggerType.MANUAL))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("拒绝重复触发");
    }

    @Test
    @DisplayName("验收②：重启后 RUNNING/RETRY_WAIT 运行被标 INTERRUPTED")
    void marksInterruptedOnRecovery() {
        PipelineRunEntity run = runStore.create("P1", TRADE_DATE, TriggerType.MANUAL, 3);

        int recovered = recovery.recover();

        assertThat(recovered).isEqualTo(1);
        assertThat(runStore.requireByRunId(run.getRunId()).getStatus())
                .isEqualTo(RunStatus.INTERRUPTED.name());
    }

    @Test
    @DisplayName("断点续跑：per-stock 阶段跳过已完成标的，不再消耗 LLM 调用")
    void resumesSkippingDoneStocks() {
        pipelineRegistry.register(lightPerStockDefinition());
        String runId = runStore.create("P3", TRADE_DATE, TriggerType.MANUAL, 3).getRunId();
        seedValuationFacts(runId, List.of(LOW_CODE, MID_CODE));
        // 模拟上一次执行已完成 LOW（kill 前写入的断点）
        itemStore.save(runId, "S1", LOW_CODE, "interpret_valuation_probe",
                RunItemStatus.DONE, null, false, 1L, null);

        runner.executeSync(runId);

        assertThat(runStore.requireByRunId(runId).getStatus()).isEqualTo(RunStatus.SUCCESS.name());
        List<PipelineRunItemEntity> s1Items = itemStore.findByRunAndStage(runId, "S1");
        assertThat(s1Items).hasSize(3);
        // LOW 复用断点不再调用；MID 正常解读；HIGH 无上游事实走单元级失败（标的级，不中断）
        assertThat(count("llm_usage")).isEqualTo(1);
        assertThat(s1Items.stream().filter(item -> LOW_CODE.equals(item.getTsCode()))
                .findFirst().orElseThrow().getStatus()).isEqualTo("DONE");
    }

    @Test
    @DisplayName("S0 不达标：RETRY_WAIT + 30 分钟延迟触发；数据补齐后同 run 续跑成功")
    void retriesGateThenResumesSameRun() {
        jdbc.update("DELETE FROM index_daily WHERE ts_code = ?", BENCHMARK);
        pipelineRegistry.register(gateOnlyDefinition());
        PipelineRunEntity run = runStore.create("P3", TRADE_DATE, TriggerType.MANUAL, 3);

        runner.executeSync(run.getRunId());

        PipelineRunEntity waiting = runStore.requireByRunId(run.getRunId());
        assertThat(waiting.getStatus()).isEqualTo(RunStatus.RETRY_WAIT.name());
        assertThat(waiting.getRetryWaitUntil()).isAfter(now());
        List<PipelineTriggerEntity> triggers = mapper(PipelineTriggerMapper.class)
                .selectDue(waiting.getRetryWaitUntil(), 10);
        assertThat(triggers).hasSize(1);
        assertThat(JsonUtils.parseMap(triggers.get(0).getPayload())).containsEntry("runId", run.getRunId());

        // 数据补齐 → RETRY 触发唤醒 → 同 run 续跑成功
        jdbc.update("INSERT INTO index_daily (ts_code, trade_date, close) VALUES (?, ?, 3500)",
                BENCHMARK, TRADE_DATE);
        runner.executeSync(run.getRunId());
        assertThat(runStore.requireByRunId(run.getRunId()).getStatus()).isEqualTo(RunStatus.SUCCESS.name());
    }

    @Test
    @DisplayName("S0 超过 22:00 仍不达标：运行置 FAILED（挂起告警）")
    void failsWhenGateExceedsDailyDeadline() {
        Clock lateClock = MutableClock.at("2026-11-26T15:30:00Z");
        PipelineProperties properties = new PipelineProperties();
        PipelineRunStore lateRunStore = new PipelineRunStore(mapper(PipelineRunMapper.class),
                new RunIdGenerator(mapper(PipelineRunMapper.class)), lateClock);
        pipelineRegistry.register(gateOnlyDefinition());
        PipelineRunEntity run = lateRunStore.create("P3", TRADE_DATE, TriggerType.MANUAL, 3);
        PipelineRunner lateRunner = newRunnerWithClock(lateClock, properties, lateRunStore);

        jdbc.update("DELETE FROM index_daily WHERE ts_code = ?", BENCHMARK);
        lateRunner.executeSync(run.getRunId());

        PipelineRunEntity failed = runStore.requireByRunId(run.getRunId());
        assertThat(failed.getStatus()).isEqualTo(RunStatus.FAILED.name());
        assertThat(failed.getErrorMsg()).contains("门禁");
    }

    @Test
    @DisplayName("触发轮询：到期 PENDING 触发被认领消费，且不重复消费")
    void pollerConsumesDueTriggerOnce() {
        List<PipelineTriggerEntity> consumed = new CopyOnWriteArrayList<>();
        PipelineTriggerPoller poller = new PipelineTriggerPoller(triggerStore, consumed::add, CLOCK, 60);
        triggerStore.enqueue(TriggerType.MANUAL, "P1", null, now().minusMinutes(1));

        poller.pollSafely();

        assertThat(consumed).hasSize(1);
        assertThat(consumed.get(0).getTriggerType()).isEqualTo(TriggerType.MANUAL.name());
        assertThat(triggerStore.consumeDue(now(), 10)).isEmpty();
    }

    // ================================================================ 流水线定义

    private PipelineDefinition fullDefinition() {
        return Pipeline.of("P1", "标的发现与深度筛选（测试）")
                .methodVersion("M1-v1.0").school("growth_trend")
                .stage("S0", Pipeline.gate(dataReadinessGate()))
                .stage("S1", Pipeline.parallel(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter"),
                        StageUnitSpec.unit("calc_valuation_percentile")))
                .stage("S2", Pipeline.serial(PoolRef.ofStage("S1"),
                        StageUnitSpec.unit("screen_test_filter")))
                .stage("S3", Pipeline.perStockParallel(PoolRef.ofStage("S2"), 2,
                        StageUnitSpec.unit(ValuationProbeInterpretUnit.UNIT_ID)))
                .stage("S4", Pipeline.perStockParallel(PoolRef.ofStage("S2"), 2,
                        StageUnitSpec.unit(ValuationProbeInterpretUnit.UNIT_ID)
                                .then(StageAction.EMIT_JUDGMENT)))
                .stage("S5", Pipeline.serial(PoolRef.ofStage("S4"),
                        StageUnitSpec.unit("calc_valuation_percentile")))
                .build();
    }

    private PipelineDefinition gateOnlyDefinition() {
        return Pipeline.of("P3", "门禁测试")
                .methodVersion("M1-v1.0").school("growth_trend")
                .stage("S0", Pipeline.gate(dataReadinessGate()))
                .stage("S1", Pipeline.parallel(PoolRef.universe(),
                        StageUnitSpec.unit("screen_test_filter")))
                .build();
    }

    private PipelineDefinition lightPerStockDefinition() {
        return Pipeline.of("P3", "续跑测试")
                .methodVersion("M1-v1.0").school("growth_trend")
                .stage("S0", Pipeline.gate(dataReadinessGate()))
                .stage("S1", Pipeline.perStockParallel(PoolRef.universe(), 2,
                        StageUnitSpec.unit(ValuationProbeInterpretUnit.UNIT_ID)))
                .build();
    }

    // ================================================================ 装配与造数

    private DataReadinessGate dataReadinessGate() {
        return new DataReadinessGate(mapper(PipelineReadinessMapper.class),
                mapper(TushareLookupMapper.class), new JudgmentProperties().getBenchmarkIndexCode(),
                List.of(), 1);
    }

    private PipelineRunner newRunnerWithClock(Clock clock, PipelineProperties properties,
                                              PipelineRunStore lateRunStore) {
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        TransactionTemplate transactionTemplate =
                new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        JudgmentEmitService emitService = new JudgmentEmitService(
                mapper(ReportMapper.class), archiveService(transactionTemplate), clock);
        PerStockExecutor perStockExecutor = new PerStockExecutor(
                unitRegistry, factStore, itemStore, emitService, properties.getPerStockConcurrency());
        return new PipelineRunner(pipelineRegistry, unitRegistry, lateRunStore, itemStore, triggerStore,
                factStore, poolManager, perStockExecutor, properties, clock);
    }

    private LlmInvoker llmInvoker(DynamicChatClientProvider chatClient, ExecutorService executor) {
        LlmProperties properties = new LlmProperties();
        LlmProperties.Profile profile = new LlmProperties.Profile();
        profile.setProvider("stub");
        profile.setModel("stub-model");
        profile.setTimeoutSeconds(30);
        profile.setInputPricePer1m(BigDecimal.ZERO);
        profile.setOutputPricePer1m(BigDecimal.ZERO);
        properties.getProfiles().put("fast", profile);
        properties.getRetry().setMaxAttempts(2);
        properties.getRetry().setInitialBackoffMillis(1);
        properties.getRetry().setMultiplier(1.0);
        properties.getRetry().setRateLimitBackoffMillis(1);
        return new LlmInvoker(chatClient, new LlmUsageStore(mapper(LlmUsageMapper.class), CLOCK),
                properties, executor);
    }

    /** 真实五重校验链：顺序即架构 §4.2.5。 */
    private ValidationChain validationChain() {
        return new ValidationChain(new ValidationValidators(
                new SchemaValidator(),
                new FactsUsageValidator(),
                new TagVocabularyValidator(new ClasspathTagVocabulary()),
                new JudgmentRuleValidator(new JudgmentRuleSetLoader(), new JudgmentRuleRegistry(List.of())),
                new ReportNumberScanner()));
    }

    private TradingDayCalendar calendar() {
        return (tradeDate, tradingDays) -> TradingDays.after(tradeDate, tradingDays);
    }

    private JudgmentArchiveService archiveService(TransactionTemplate transactionTemplate) {
        return new JudgmentArchiveService(
                mapper(JudgmentMapper.class),
                mapper(JudgmentUnitRefMapper.class),
                new JudgmentArchiveContextResolver(mapper(TushareLookupMapper.class),
                        mapper(UnitFactMapper.class)),
                new JudgmentIdGenerator(),
                new JudgmentPayloadAssembler(TradingDays::after),
                new BenchmarkResolver(mapper(SwIndustryMemberMapper.class), new JudgmentProperties()),
                JudgmentReferenceChecker.none(),
                transactionTemplate,
                CLOCK);
    }

    private void seedValuationFacts(String runId, List<String> codes) {
        CalcValuationPercentileUnit computeUnit = new CalcValuationPercentileUnit(
                mapper(DailyBasicMapper.class), mapper(SwIndustryMemberMapper.class));
        factStore.saveAll(runId, TRADE_DATE, computeUnit
                .computeBatch(new FactContext(TRADE_DATE, runId), StockPool.of("UNIVERSE", codes))
                .facts());
    }

    private void seedData() {
        List<String> codes = List.of(LOW_CODE, MID_CODE, HIGH_CODE);
        for (String code : codes) {
            ValuationFixtures.stock(jdbc, code, "标的" + code.substring(0, 6));
            ValuationFixtures.industryMember(jdbc, code, INDUSTRY, "20200101", null);
            jdbc.update("INSERT INTO daily (ts_code, trade_date, close) VALUES (?, ?, 12.4)", code, TRADE_DATE);
            jdbc.update("INSERT INTO adj_factor (ts_code, trade_date, adj_factor) VALUES (?, ?, 1.25)",
                    code, TRADE_DATE);
        }
        List<String> dates = ValuationFixtures.datesEndingAt(TRADE_DATE, 500);
        List<String> history = dates.subList(0, 499);
        for (String code : codes) {
            ValuationFixtures.series(jdbc, code, history, ValuationFixtures.linearPe("10", "0.02"),
                    "1.5", "1.1", "4.8", "1000000");
        }
        ValuationFixtures.dailyBasic(jdbc, LOW_CODE, TRADE_DATE, "10.02", "1.5", "1.1", "4.8", "1000000");
        ValuationFixtures.dailyBasic(jdbc, MID_CODE, TRADE_DATE, "15", "1.5", "1.1", "4.8", "1000000");
        ValuationFixtures.dailyBasic(jdbc, HIGH_CODE, TRADE_DATE, "19.9", "1.5", "1.1", "4.8", "1000000");
        jdbc.update("INSERT INTO index_daily (ts_code, trade_date, close) VALUES (?, ?, 3500)",
                BENCHMARK, TRADE_DATE);
        jdbc.update("INSERT INTO trade_cal (exchange, cal_date, is_open, pretrade_date) "
                + "VALUES ('SSE', ?, '1', '20261125')", TRADE_DATE);
    }

    private java.time.LocalDateTime now() {
        return CLOCK.instant().atZone(CLOCK.getZone()).toLocalDateTime();
    }

    private long count(String tableFragment) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM " + tableFragment, Long.class);
        return count == null ? 0L : count;
    }

    private <T> T mapper(Class<T> type) {
        return SchemaTestSupport.mapper(jdbc, type);
    }
}
