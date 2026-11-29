# T12 pipeline-engine：DSL 与 Runner 实施计划

## Context

T12 是 Phase C 的地基任务：为 P1（标的发现与深度筛选）实现唯一执行引擎。前置的 T6-T10 已落地能力单元框架
（SPI/运行时/L3 校验链/compute 单元/判断存档），`pipeline_run`/`pipeline_run_item`/`pipeline_trigger`/`report`
四张表已在 `db/schema.sql`（L1132-L1205）就位但无代码。T12 交付：`pipeline/dsl + runner + run + trigger` 包 + 单测。

依据：`docs/技术架构与模块设计.md` §4.3（DSL 示例与编排要点）、`docs/开发任务计划.md` T12（7 条需求 + 4 条验收）、
`docs/T12前设计复查与改造记录.md`（4 条前置契约：事实按 runId 追加隔离、存档传 runId、交易日有效期、行情起点前置校验）。
**禁改**：T6 SPI、T8 模板骨架（`AbstractInterpretUnit` 等）。

## 现有可复用契约（探索结论）

- SPI：`ComputeUnit.computeBatch(FactContext, StockPool) → BatchFactResult`、`InterpretUnit.interpret(FactBundle) → InterpretResult`；
  元数据从 `@CapabilityUnit(id/version/type/scope/modelProfile)` 注解读取，`UnitRegistry.Entry` 提供查询。
- `FactStore.saveAll(runId, tradeDate, facts)` 已按 run 追加幂等（同 run 同内容 no-op、变内容拒绝）；
  `findByTradeDateAndTsCode(runId, ...)` 支撑 S3 入口按标的装配 `FactBundle.builder(tsCode, tradeDate, runId).putAll(...).seal()`。
- `AbstractInterpretUnit.interpret()` 是 final 模板：内部完成 L3 校验、≤2 次重试、耗尽后自动产出
  `InterpretResult.degraded(...)`（5 交易日有效期）——**Runner 不需要自己做 L3 降级**，只需把 degraded 结果照常走存档路径。
- `JudgmentArchiveService.archive(JudgmentArchiveRequest)`（synchronized）：
  请求含 `tsCode/tradeDate/pipelineId/runId/reportId/reportRef/MethodSnapshot/JudgmentInput`，
  行情起点与基准快照由存档器内部强制校验（取不到即拒绝）——前置契约 ②③④ 由它兜底。
- `TradingDayCalendar.plusTradingDays`（交易日口径）；`TushareLookupMapper.selectListedStockCodes()`（UNIVERSE 池源）。
- 测试基座：`support/SchemaTestSupport.newJdbcTemplate()` + `mapper(X.class)`、`StubChatClientProvider`（mock LLM）、
  `it/T11ClosureChainIntegrationTest` 是全链路组装的直接范本。
- 互斥/恢复参考：`tushare/ingest/service/IngestOrchestrator`（AtomicBoolean + 状态流转 + 进度恢复）。

## 关键设计决策（文档未定死、本计划拍板）

1. **标的池推导**：阶段输出池 = 输入池；若阶段含 `screen_*` 单元，则按该 run 的事实过滤——约定
   **screen 单元逐标的 payload 必须含布尔字段 `passed`**（T13 screen 单元按此契约实现）；
   `passed=true` 留池。池快照（stage → 池名/进出数量/剔除数）序列化 JSON 记入 `pipeline_run` 新列 `pool_meta`（见下）。
2. **interpret 结构化摘要通道**：Runner 为每只标的维护一个 `FactBundle.Builder`；阶段内单元按声明顺序串行，
   每次调用前 `builder.seal()` 产出只读视图；单元成功返回后，若 `judgmentBlock` 含 `structured_summary`（Map），
   则包装为 `FactResult(unitId=该单元, dataStatus=COMPLETE)` 放回 builder，供后续单元的 prompt 消费。
   利用 `FactBundle.seal()` 可重复调用的既有语义。
3. **run_item 粒度**：一行 = (run_id, stage, ts_code)，unit_id 记该标的在该阶段最后执行/失败的单元。
   续跑规则：perStockParallel 阶段跳过 DONE 标的（保住 LLM 成本）；BATCH 阶段全量重算（FactStore 幂等，无副作用）。
4. **schema 变更（1.0 前删库重建，不做迁移）**：`pipeline_run` 增加一列
   `pool_meta TEXT NULL`（池收缩过程 = run 元数据）。同提交更新 schema.sql 注释 + 实体 + 相关测试。
   三张 pipeline 表均无 `updated_at` 列 → 新实体**不继承 BaseEntity**（沿 `IngestLogEntity` 先例，类 Javadoc 说明）。
5. **降级矩阵 DSL**：T12 不引入 `.downgrade(...)` 配置化矩阵——降级行为已由 `AbstractInterpretUnit`
   （机械降级判断）+ Runner（degraded 照常存档）固定为单一受控路径；待 T14/T18 出现差异化需求再抽象（记录偏差）。
6. **emitJudgment**：仅允许出现在 perStockParallel 阶段（启动期校验）。动作 = 写 report 占位行
   （status=READY/DEGRADED、report_no=`RPT-{runId}-{ts_code}`、file_path 空，T18 归档真实文件）→
   组装 `MethodSnapshot`（methodVersion/school 取自 PipelineDefinition，units 取自 FactBundle 全部事实）→
   调 `JudgmentArchiveService.archive`。存档异常按标的级失败处理（run_item FAILED，其余继续）。
7. **调度**：仓库尚无 `@Scheduled`。新增 `PipelineTriggerPoller`：单线程 `ScheduledExecutorService`
   （`PipelineConfig` 装配、`pipeline.trigger-poll-enabled` 可关，测试关闭），每分钟扫
   `pipeline_trigger` 中 `PENDING && execute_at<=now`，认领（乐观 UPDATE→CONSUMED）后调 Runner。
   RETRY 触发 payload 携带 runId → Runner 走 resume 路径复用原 run。
8. **run_id**：`R-{yyyyMMdd}-{pipelineId}-{seq}`，seq 复用 `JudgmentIdGenerator` 的「当日序号」思路，单独实现于 pipeline/run。

## 新增文件清单

### data 层（SQL 唯一出口）
- `data/entity/PipelineRunEntity.java` / `PipelineRunItemEntity.java` / `PipelineTriggerEntity.java` / `ReportEntity.java`
- `data/mapper/PipelineRunMapper.java`（BaseMapper + findByRunId/findRunningByPipeline/markStatus 带 update_at 语义列）
- `data/mapper/PipelineRunItemMapper.java`（insertIgnore 按 (run_id, stage, ts_code)、selectByRun、markStatus）
- `data/mapper/PipelineTriggerMapper.java`（insert、selectDue、claim 乐观更新）
- `data/mapper/ReportMapper.java`（insert + selectById；T12 只写占位元数据）
- `data/mapper/PipelineReadinessMapper.java`（S0 数据就绪检查的类型化 @Select：daily/adj_factor/daily_basic 按 trade_date 计数、
  index_daily 按 trade_date + 指数代码清单计数——覆盖前置契约④基准与行业指数覆盖度）

### pipeline 域
- `pipeline/package-info.java`（职责/依赖：允许 common/config(属性)/data/capability/judgment；不变量：唯一解释器）
- `pipeline/PipelineErrorCode.java`（5001 段：RUN_CONFLICT/INVALID_DEFINITION/RUN_NOT_FOUND/TRIGGER_CONFLICT 等，只增不改）
- `pipeline/dsl/`：`Pipeline`（`.of(id,name).stage(...).build()` 建造器）、`PipelineDefinition`（纯数据 record）、
  `StageDefinition`、`StageType`（GATE/PARALLEL/SERIAL/PER_STOCK_PARALLEL）、`PoolRef`（ROOT/OF_STAGE）、
  `StageUnitSpec`（unitId + then(emitJudgment)）、`StageGate`（函数式接口）+ `GateResult`、
  `PipelineValidator`（启动期校验：阶段类型×scope 匹配——parallel/serial 仅 BATCH、perStockParallel 仅 PER_STOCK；
  parallel 阶段内 unitId 唯一；emitJudgment 仅限 perStockParallel；池引用只能指向更早阶段；stageId 唯一）
- `pipeline/runner/`：`PipelineRunner`（唯一解释器：状态机 S0→S5、互斥、超时守卫、async 提交 + 同步 executeSync 供测试）、
  `PipelineRegistry`（PipelineDefinition 注册 + 与 UnitRegistry 联动校验）、`PoolManager`（池推导 + pool_meta 快照）、
  `DataReadinessGate`（S0 实现，读 PipelineReadinessMapper）、`JudgmentEmitService`（emitJudgment 动作：
  report 占位 + MethodSnapshot 组装 + archive）、`PerStockExecutor`（虚拟线程 + 共享 `Semaphore`（默认 4，跨 S3/S4 同 run 共享））
- `pipeline/run/`：`RunStatus`（PENDING/RUNNING/SUCCESS/FAILED/RETRY_WAIT/INTERRUPTED）、`RunItemStatus`
  （PENDING/RUNNING/DONE/FAILED/SKIPPED）、`TriggerType`（SCHEDULED/MANUAL/RETRY）、`RunIdGenerator`、
  `PipelineRunStore` / `PipelineRunItemStore`（run/run_item 唯一读写口，计数器更新）、
  `PipelineRecovery`（启动期扫描 RUNNING/RETRY_WAIT → INTERRUPTED；ApplicationRunner，类似 `UnitRegistryInitializer`）
- `pipeline/trigger/`：`TriggerStatus`、`PipelineTriggerStore`（enqueue/claim）、`PipelineTriggerPoller`

### config
- `config/PipelineProperties.java`（`pipeline.*`：per-stock 并发 4、重试延迟 30min、每日截止 22:00、
  总时长上限 2h、触发轮询开关+间隔）
- `config/PipelineConfig.java`（装配以上纯类；收集 `ObjectProvider<PipelineDefinition>` 注册进 PipelineRegistry；
  装配 Poller 调度器；测试用 profile 关闭轮询）

### 测试（`src/test/java/com/arthur/refineloop/...`）
- `pipeline/dsl/PipelineValidatorTest`（scope 错配、池引用前向、emitJudgment 位置等启动期校验用例）
- `it/T12PipelineEngineIntegrationTest`（沿 T11 范本）：
  - 全链路：测试流水线 S0(gate)→S1(parallel: calc_valuation_percentile + 测试 screen 单元)→S2(serial: screen)→
    S3(perStockParallel: probe interpret)→S4(perStockParallel: probe + emitJudgment)→S5(serial: calc)，
    StubChatClientProvider mock LLM，断言 run SUCCESS、unit_fact/judgment/report/run_item/pool_meta 落库正确、
    池收缩 800→N 量级语义（测试数据规模缩小）
  - 断点恢复：预置 RUNNING run + 部分 DONE run_item → `PipelineRecovery` 标 INTERRUPTED → resume 跳过 DONE 标的
  - 互斥：RUNNING 期间二次触发抛 5001
  - RETRY_WAIT：gate 失败 → run RETRY_WAIT + 30min 后 trigger 入队；22:00 后 gate 失败 → run FAILED
- `support/`：测试用 `StubScreenUnit`（BATCH，payload 带 passed）等夹具

### 文档与规范同步（同提交）
- `db/schema.sql`：pipeline_run 加 `pool_meta TEXT NULL` + 注释
- `.claude/rules/01-工程结构与包结构.md`：§3 结构图 pipeline 落地、§4 依赖矩阵加 pipeline 行
  （pipeline→common/config/data/capability/judgment ✓；ops/tushare/user/judgment/capability→pipeline ✗）
- `src/test/.../architecture/ArchitectureRulesTest.java`：按矩阵补 pipeline 规则
- `CLAUDE.md` §1 进度、§3 目录树更新
- `docs/开发任务计划.md`：T12 实施说明（含偏差记录：downgrade DSL 暂缓、报告占位待 T18）

## 执行顺序

1. schema 列 + 实体 + Mapper（含 PipelineReadinessMapper）
2. PipelineErrorCode / PipelineProperties / dsl 包（定义 + 校验器）+ ValidatorTest
3. run/trigger 包（Store、状态枚举、IdGenerator、Recovery、Poller）
4. runner 包（Runner、PoolManager、DataReadinessGate、JudgmentEmitService、PerStockExecutor）+ PipelineConfig
5. 集成测试（全链路 → 恢复 → 互斥 → RETRY_WAIT）
6. ArchUnit 规则 + 规范文档 + CLAUDE.md + 任务计划更新

## 验证

```bash
mvn -B test        # 全量后端测试（真实 SQLite 临时库，不联网）：含 T12 新增单测/集成测试 + ArchUnit
```
验收对照：①2~3 个已有单元拼流水线跑通 S0→S5（mock LLM）✓ ②断点恢复单测 ✓ ③互斥单测 ✓ ④scope 校验单测 ✓。
无前端改动；无新增端点（运行看板 API 属 T19+）。纯本地验证无需 Tushare token / LLM Key。
