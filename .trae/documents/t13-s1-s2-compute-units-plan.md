# T13 实施方案：S1/S2 五个 compute 单元

## Context

T12 已交付流水线引擎（DSL/Runner/池收缩 `passed` 契约/触发持久化）。T13 落地 S1/S2 的全部计算层：5 个
BATCH compute 单元 + 各自 8 段式 SPEC.md + 单测，使 P1 的初筛（~5000→~800）与硬伤剔除（→~30-50）真实可用。
全部单元只读本地表、纯函数、分页读数（架构 §4.3 BATCH 纪律）；**禁改 T9 已完成单元**（calc_valuation_percentile）。

已拍板（用户确认）：**screen_universe_baseline 置于 S1 末尾 serial 阶段**，初筛排序消费同 run 的
趋势/成长/估值事实（能力详案 7.2 因子子集 + 共享权重配置口径）；P1 编排定义的拆阶段接线属 T15，T13 只保证
单元能力自洽（有事实就算分，缺因子显式降级）。

## 公共底座（先做）

1. **ta4j 依赖落地**：pom 已有 `ta4j.version=0.22.6` 属性与架构文档 §1 登记，补 `org.ta4j:ta4j-core` 依赖声明。
2. **新 Mapper**（data 层，类型化 @Select，沿 DailyBasicMapper 分页窗口模式）：
   - `DailyMapper`：按标的页 × 交易日窗口读日线序列（单元2/11；区分复权因子需求由调用方 join adj_factor）
   - `IndexDailyMapper`：基准指数（000300.SH，取 JudgmentProperties.benchmarkIndexCode）窗口序列
   - `FinaIndicatorMapper`：按标的集合 × 最近 N 报告期（end_date 排序）
   - `FinaAuditMapper` / `PledgeStatMapper` / `ShareFloatMapper` / `StkHolderNumberMapper`：红旗数据源
   - `StockBasicMapper`：在市清单扩展（name/list_status/list_date，ST 识别与上市天数）
   - `stock_suspend_d` 查询并入 `TushareLookupMapper`（selectSuspendedCodes(tradeDate)）
   - `UnitFactMapper.selectByRunId(runId)`：baseline 跨单元事实批量读取
3. **配置**（阈值全部配置化，验收「阈值可在配置调整」）：
   - `config/ScreeningProperties`（`screening.*`）：流动性/市值/上市天数/解禁比例/质押比例/股东户数增幅等阈值
   - `config/ScoringProperties`（`scoring.*`）：因子权重表（趋势/成长/估值/量价），**S1 初筛排序与 S5 精排共用同一配置源**（口径一致铁律）；权重键含版本号字段（`weight_version`），方法版本强校验属 T16，T13 先落配置与字段
4. **复用**：`CalcValuationPercentileUnit` 的分页骨架、`ValuationFactSchema`/`ValuationFactBuilder` 的
   Schema+Builder 组织方式、`docs/units/calc_valuation_percentile/SPEC.md` 作为 8 段式模板。

## 五个单元设计（口径为方案拍板，冻结进各自 SPEC.md 后实现）

### 1. screen_universe_baseline（S1 末尾，过滤+初筛排序）
- 输入：stock_basic、daily（当日）、daily_basic（当日）、stock_suspend_d、同 run 事实（趋势/成长/估值）
- 硬过滤 → `passed=false`：ST/*ST/退市整理（name 匹配 + list_status）、当日停牌、上市不足 250 交易日、
  当日成交额 < 3000 万、流通市值 < 20 亿（阈值走 ScreeningProperties）
- 初筛排序：因子横截面 0-1 标准化后加权 —— 成交额、趋势强度（unit2）、成长分位（unit3）、估值分位反向（unit4）；
  **输出必须含因子得分明细**（`score_detail`，可解释铁律）；缺某因子 → `data_gaps` 注明并用可得因子重归一
- payload：`passed`、`rank_score`、`score_detail{}`、`filters{}`（各过滤项布尔明细）、`data_status`

### 2. calc_trend_strength（ta4j）
- 输入：daily+adj_factor 后复权收盘 ×250 交易日；index_daily 基准同窗口
- 指标：均线站位计数（close > MA20/60/120/250）、250 日区间位置、RS 相对强度（个股/基准 250 日收益比的横截面分位）、
  52 周高点距离 `close/max250 - 1`、波动收缩四项检查的可计算化（近 8 周周振幅收窄比）
- 窗口 < 250 → DEGRADED（notes 注明实际窗口）；< 60 → MISSING
- payload：`ma_above_count`、`range_position`、`rs_ratio`、`rs_percentile`、`dist_52w_high`、`contraction_ratio`

### 3. calc_growth_screen
- 输入：fina_indicator 最近 8 个报告期 + forecast/express 最新披露
- 指标：营收同比、扣非净利同比、增长加速度（本期同比−上期同比）、盈利质量信号（经营现金流/净利 ≥0.5、
  扣非占比）、ROE；无最新报告期 → data_gaps + DEGRADED
- payload：`rev_yoy`、`np_yoy`、`acceleration`、`ocf_np_ratio`、`roe`、`growth_score`（0-1）

### 4. calc_key_levels（不复权口径，payload 声明 `price_basis=unadjusted`）
- 输入：daily 原始收盘 ×60（禁止复权——判断档价位须与实际盘面一致）
- 指标：20 日高低点（support/resistance）、ATR14 → 止损 = close − 2×ATR、波动收缩区间上下沿（近 10 日振幅）
- payload：`support_20d`、`resistance_20d`、`atr14`、`stop_loss_2atr`、`contraction_low/high`；
  现价已低于 2×ATR 止损 → `stop_loss_2atr=null` + notes（能力详案 §9 边界豁免口径）

### 5. screen_financial_redflag（S2 硬伤剔除）
- 五类红旗（阈值走配置）：质押比例（pledge_stat > 40%）、未来 30 日解禁市值/流通市值（share_float > 10%）、
  审计非标（fina_audit 意见类型白名单外）、连续亏损（fina_indicator 最近 2 期扣非净利 < 0）、
  股东户数激增（stk_holdernumber 环比 > 30%）
- 语义：任一红旗 → `passed=false`；`red_flags[]`（逐项含数据日期）；**部分覆盖降级**——某数据源整表缺数/过期
  → 该项记 `partial=true` 进 notes，按已检项判定（7.3 降级矩阵）
- payload：`passed`、`red_flags[]`、`coverage{}`（各数据源检查覆盖状态）

## 交付物

- 5 个单元类 + Schema/Builder：`capability/units/compute/`（每单元 `XxxFactSchema` + `XxxFactBuilder` + 单元类）
- 5 份 `docs/units/{unit_id}/SPEC.md`（8 段式，含拍板口径与阈值默认值）
- 单测：`capability/units/compute/` 下每单元 ≥6 用例（正常/边界/缺失 各 ≥2，验收口径），SQLite 临时库造数沿 T9 模式
- config：ScreeningProperties、ScoringProperties + application.yml 配置段
- P1 全链路接线与真实数据全市场跑批（验收②③的量级验证）属 T15/P1 定义落地，T13 用造数验证过滤逻辑与行数量级语义

## 执行顺序

1. ta4j 依赖 + Mapper 层（DailyMapper/IndexDailyMapper/Fina* /Pledge/ShareFloat/StkHolderNumber/StockBasicMapper/UnitFactMapper.selectByRunId）
2. ScreeningProperties/ScoringProperties + yml
3. 逐单元：SPEC.md → Schema/Builder → 单元类 → 单测（顺序：4 key_levels → 2 trend → 3 growth → 5 redflag → 1 baseline，依赖从简到繁）
4. ArchUnit 回归 + `mvn -B test` 全量

## 验证

```bash
mvn -B test   # 新增 ≥30 个单元测试 + 全量回归（ArchUnit 含 data 层新 Mapper 合规检查）
```
验收对照：①每单元 正常/边界/缺失 ≥2 用例 ✓（单测）；②③真实数据全市场跑批与 ~800/~30-50 量级 → 留待 T15 接入 P1 后人工执行（本任务先以造数用例验证行数量级语义与分页不爆内存/连接）。
