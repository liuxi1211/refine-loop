---
unit_id: calc_trend_strength
version: v1.0
type: compute
scope: BATCH
category: 技术分析类
pipeline: P1 / S1（初筛排序输入）与 S3（判断参考）
status: implemented
since: 2026-11-29
---

# calc_trend_strength · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》第 7 章 Spec B（趋势强度）；框架范式：《技术架构与模块设计》4.2.3。
> 口径变更 = 单元升版（详案 9.1）。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `calc_trend_strength` |
| 名称 | 趋势强度计算 |
| 类别 | 技术分析类（通用层） |
| 类型 | `compute`（仅 L1，无 LLM） |
| 版本 | `v1.0`（事实 Schema 同步 `v1.0`） |
| 粒度 | `BATCH`：一次执行处理整池，内部分页读日线（`PAGE_SIZE=50`） |
| 所属流水线 | P1 S1（初筛排序的趋势因子来源）/ S3；实现 `CalcTrendStrengthUnit` + `TrendFactBuilder` + `TrendIndicators`（ta4j 薄封装） |
| 输入 | `daily` + `adj_factor`（后复权收盘，400 自然日窗口 ≈ 250 交易日）；`index_daily`（基准，`JudgmentProperties.benchmarkIndexCode`） |

## ① 方法论来源

- 能力详案 7.2 因子子集：趋势 = 均线站位 + 区间位置 + 相对强度 + 高点距离 + 波动收缩；
- 流派：趋势（本单元是趋势流派的核心事实源，但对 S1 全池统一输出）；
- 复权口径与 `calc_key_levels` 相反：收益类指标必须后复权（`close × adj_factor`），
  否则每次除权都制造一次假跌幅。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 主来源表 | `daily`（价格=元）`LEFT JOIN adj_factor` |
| 辅助表 | `index_daily`（基准指数收盘序列，单只一次读取） |
| 使用字段 | `close, high, low, trade_date`（OHLC 中 high/low 供周振幅） |
| 历史窗 | `[tradeDate − 400 自然日, tradeDate]`，约 250 个交易日 |
| 取数方式 | 按池分页（`DailyMapper.selectWindow`）；指数序列一次读取（单只指数 ~250 行） |
| 缺失处理 | 复权因子缺行 → 该行按未复权价参与计算 + notes 留痕；指数序列缺失 → RS 不输出 + notes |
| 禁止 | 远端取数、`LocalDate.now()`、写库 |

## ③ 计算规范

### 公式（全部基于后复权收盘序列）

1. **均线站位**：`ma_above_count` = 四条均线（MA20/60/120/250，ta4j SMA）中「最后一根收盘 > SMA」的条数；
   `ma_count_basis` = 样本足够的周期数（不足 250 根时 MA120/250 不可算，basis 如实缩小）。
2. **区间位置**：`range_position = (last − min) / (max − min)`，保留 4 位；平台期（max == min）不适用。
3. **RS 相对强度（两阶段横截面）**：
   - 阶段一：`rs_ratio = (1 + 个股区间收益) / (1 + 基准区间收益)`，保留 4 位；
   - 阶段二：`rs_percentile = rs_ratio 在全池的经验 CDF 分位（0~100）`（复用 `EmpiricalPercentile.cdf`）。
   - 分位必须看全池：分页只影响内存，不影响分位口径。
4. **高点距离**：`dist_52w_high = last / max − 1`（含当日样本，恒 ≤ 0），保留 4 位。
5. **波动收缩比**：按自然周（ISO 周一为界）聚合周振幅 = (周内最高 − 周内最低)/周内均价；
   `contraction_ratio = 近 4 周平均振幅 / 前 4 周平均振幅`（<1 表示收缩）；不足 8 个完整周不输出。

### 输出事实表 Schema（`trend_fact` v1.0）

```json
{
  "ts_code": "000001.SZ",
  "trade_date": "20261126",
  "data_status": "ok",
  "price_basis": "adjusted",
  "trend": {
    "ma_above_count": {"value": 4, "unit": "个"},
    "ma_count_basis": {"value": 4, "unit": "个"},
    "range_position": {"value": 0.8321, "unit": "ratio"},
    "rs_ratio": {"value": 1.3623, "unit": "ratio"},
    "rs_percentile": {"value": 92.50, "unit": "pct"},
    "dist_52w_high": {"value": -0.0512, "unit": "ratio"}
  },
  "volume": {"contraction_ratio": {"value": 0.7312, "unit": "ratio"}},
  "window": {"sample_days": {"value": 250, "unit": "交易日"}},
  "notes": []
}
```

**指标路径**：`trend.ma_above_count`、`trend.ma_count_basis`、`trend.range_position`、
`trend.rs_ratio`、`trend.rs_percentile`、`trend.dist_52w_high`、`volume.contraction_ratio`、
`window.sample_days`。常量集中在 `TrendFactSchema`。

## ④ 解读规范

不适用（compute 单元不产叙事）。S1 的 `screen_universe_baseline` 消费 `trend.rs_percentile`
作趋势因子；interpret 单元引用时必须携带 `price_basis=adjusted` 口径说明。

## ⑤ 结构化输出契约

- 事实落 `unit_fact`：`data_status` 列取 `COMPLETE/DEGRADED/MISSING`；幂等键含 `run_id`，只追加不覆盖；
- 下游 `facts_used` 只能引用上述指标路径，且必须携带同口径 `unit`；
- 本单元不产判断块。

## ⑥ 质量要求

1. **横截面公平**：RS 分位基于同 run 同窗口的全池比率，分页不改变分位；
2. **复权口径显式声明**：`price_basis=adjusted`，与档位单元的 `unadjusted` 形成对照；
3. **数字可溯源**：每个数值是带单位的指标叶子；notes 不写数字；
4. **确定性**：同输入必同输出；ta4j 只做 SMA，bar 时间戳不参与计算。

## ⑦ 失效与降级

| 场景 | data_status | 输出 | 下游行为 |
|---|---|---|---|
| 窗口缺行 / 收盘缺失 | `MISSING` | 仅身份字段 + notes | interpret 标注「数据异常」 |
| 行数 < 60 | `MISSING` | 仅身份字段 | 趋势框架不可算 |
| 行数 < 250 | `DEGRADED` | 实际窗口的指标 + basis 缩小 + notes | 结论须注明窗口不足 |
| 基准指数序列缺失 | `COMPLETE`（附 note） | `rs_ratio`/`rs_percentile` 省略 | S1 排序重归一（缺因子降级） |
| 复权因子部分缺行 | 附 note | 相应行按未复权价参与 | 口径可追溯 |
| 平台期 / 完整周不足 | 附 note | 对应指标省略 | 缺因子降级 |

## ⑧ 测试要求

`src/test/java/.../capability/units/compute/CalcTrendStrengthUnitTest`（真实 SQLite + 真实 Mapper，
夹具为「指数线性 +0.0996、强势股 +0.498、同步股与指数同幅」）：

| 用例 | 断言要点 |
|---|---|
| 正常窗口（250 根双股+指数） | 强势股 ma_above=4/4、range=1、rs_ratio=1.3623、rs_percentile=100.00；同步股 rs=1.0000、分位 50.00；收缩比 <1 |
| 不足满窗（100 根） | `DEGRADED`；MA 只对 20/60 计数（basis=2）；note 含「不足满窗」 |
| 窗口过短（50 根） | `MISSING`；无 trend/volume/window 块 |
| 整段缺行 | `MISSING`；不沿用历史窗口 |
| 基准缺失 | RS 两指标省略 + note；其余照常 `COMPLETE` |
| 复权因子部分缺失 | note 含「复权因子」，计算不中断 |
| 平台期 | range_position 省略 + note；均线站位 0 |
| 分页（pageSize=1） | 与整池计算结果一致（分位不受分页影响） |
| 空池 / 窗口起点 | 空结果、`20261126→20251022` |
