package com.arthur.refineloop.config;

import com.arthur.refineloop.capability.runtime.FactStore;
import com.arthur.refineloop.capability.runtime.UnitRegistry;
import com.arthur.refineloop.data.mapper.PipelineReadinessMapper;
import com.arthur.refineloop.data.mapper.PipelineRunItemMapper;
import com.arthur.refineloop.data.mapper.PipelineRunMapper;
import com.arthur.refineloop.data.mapper.PipelineTriggerMapper;
import com.arthur.refineloop.data.mapper.ReportMapper;
import com.arthur.refineloop.data.mapper.TushareLookupMapper;
import com.arthur.refineloop.judgment.JudgmentArchiveService;
import com.arthur.refineloop.pipeline.dsl.PipelineValidator;
import com.arthur.refineloop.pipeline.run.PipelineRecovery;
import com.arthur.refineloop.pipeline.run.PipelineRunItemStore;
import com.arthur.refineloop.pipeline.run.PipelineRunStore;
import com.arthur.refineloop.pipeline.run.RunIdGenerator;
import com.arthur.refineloop.pipeline.runner.JudgmentEmitService;
import com.arthur.refineloop.pipeline.runner.PerStockExecutor;
import com.arthur.refineloop.pipeline.runner.PipelineRegistry;
import com.arthur.refineloop.pipeline.runner.PipelineRunner;
import com.arthur.refineloop.pipeline.runner.PoolManager;
import com.arthur.refineloop.pipeline.trigger.PipelineTriggerPoller;
import com.arthur.refineloop.pipeline.trigger.PipelineTriggerStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * 流水线域装配：定义校验/注册、运行状态、触发轮询与唯一解释器。
 *
 * <p>与 {@code CapabilityConfig}/{@code JudgmentConfig} 同构：领域类保持纯类，
 * Spring 装配只在这一处显式声明。流水线定义（{@code PipelineDefinition} Bean）在
 * {@code PipelineDefinitionInitializer} 中注册——必须晚于能力单元注册（{@code @Order}），
 * 因为注册期校验依赖 {@code UnitRegistry}。
 */
@Configuration
public class PipelineConfig {

    @Bean
    public PipelineValidator pipelineValidator(UnitRegistry unitRegistry) {
        return new PipelineValidator(unitRegistry);
    }

    @Bean
    public PipelineRegistry pipelineRegistry(PipelineValidator validator) {
        return new PipelineRegistry(validator);
    }

    @Bean
    public RunIdGenerator runIdGenerator(PipelineRunMapper runMapper) {
        return new RunIdGenerator(runMapper);
    }

    @Bean
    public PipelineRunStore pipelineRunStore(PipelineRunMapper runMapper,
                                             RunIdGenerator idGenerator,
                                             Clock clock) {
        return new PipelineRunStore(runMapper, idGenerator, clock);
    }

    @Bean
    public PipelineRunItemStore pipelineRunItemStore(PipelineRunItemMapper itemMapper, Clock clock) {
        return new PipelineRunItemStore(itemMapper, clock);
    }

    @Bean
    public PipelineTriggerStore pipelineTriggerStore(PipelineTriggerMapper triggerMapper, Clock clock) {
        return new PipelineTriggerStore(triggerMapper, clock);
    }

    @Bean
    public PoolManager poolManager(TushareLookupMapper lookupMapper) {
        return new PoolManager(lookupMapper);
    }

    @Bean
    public JudgmentEmitService judgmentEmitService(ReportMapper reportMapper,
                                                   JudgmentArchiveService archiveService,
                                                   Clock clock) {
        return new JudgmentEmitService(reportMapper, archiveService, clock);
    }

    @Bean
    public PerStockExecutor perStockExecutor(UnitRegistry unitRegistry,
                                             FactStore factStore,
                                             PipelineRunItemStore itemStore,
                                             JudgmentEmitService judgmentEmitService,
                                             PipelineProperties properties) {
        return new PerStockExecutor(unitRegistry, factStore, itemStore, judgmentEmitService,
                properties.getPerStockConcurrency());
    }

    @Bean
    public PipelineRunner pipelineRunner(PipelineRegistry pipelineRegistry,
                                         UnitRegistry unitRegistry,
                                         PipelineRunStore runStore,
                                         PipelineRunItemStore itemStore,
                                         PipelineTriggerStore triggerStore,
                                         FactStore factStore,
                                         PoolManager poolManager,
                                         PerStockExecutor perStockExecutor,
                                         PipelineProperties properties,
                                         Clock clock) {
        return new PipelineRunner(pipelineRegistry, unitRegistry, runStore, itemStore, triggerStore,
                factStore, poolManager, perStockExecutor, properties, clock);
    }

    /** 启动期断点恢复：RUNNING/RETRY_WAIT → INTERRUPTED（须晚于能力单元与定义注册）。 */
    @Bean
    public ApplicationRunner pipelineRecoveryRunner(PipelineRunStore runStore, Clock clock) {
        PipelineRecovery recovery = new PipelineRecovery(runStore, clock);
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) {
                recovery.recover();
            }
        };
    }

    /**
     * 流水线定义注册：收集全部 {@code PipelineDefinition} Bean 并校验注册（fail-fast）。
     *
     * <p>用 {@link ObjectProvider} 而不是 {@code List} 参数：当前还没有生产流水线 Bean
     * （P1 随 T13/T14 单元落地后接入），零定义是合法状态。
     */
    @Bean
    public ApplicationRunner pipelineDefinitionInitializer(PipelineRegistry registry,
                                                           ObjectProvider<com.arthur.refineloop.pipeline.dsl.PipelineDefinition> definitions) {
        return new ApplicationRunner() {
            @Override
            public void run(ApplicationArguments args) {
                definitions.orderedStream().forEach(registry::register);
            }
        };
    }

    /** 触发轮询器：默认开启，测试可用 {@code pipeline.trigger-poll-enabled=false} 关闭。 */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "pipeline.trigger-poll-enabled", havingValue = "true", matchIfMissing = true)
    public PipelineTriggerPoller pipelineTriggerPoller(PipelineTriggerStore triggerStore,
                                                       PipelineRunner runner,
                                                       PipelineProperties properties,
                                                       Clock clock) {
        Logger log = LoggerFactory.getLogger(PipelineTriggerPoller.class);
        PipelineTriggerPoller poller = new PipelineTriggerPoller(triggerStore, runner::consumeTrigger,
                clock, properties.getTriggerPollIntervalSeconds());
        poller.start();
        log.info("[pipeline] 触发轮询 Bean 装配完成");
        return poller;
    }
}
