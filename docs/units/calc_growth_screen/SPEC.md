---
unit_id: calc_growth_screen
version: v1.0
type: compute
scope: BATCH
category: 基本面分析类
pipeline: P1 / S1（初筛排序输入）与 S3（判断参考）
status: implemented
since: 2026-11-29
---

# calc_growth_screen · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》7.2 成长因子子集；框架范式：《技术架构与模块设计》4.2.3。
> 口径变更 = 单元升版（详案 9.1）。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `calc_growth_screen` |
| 名称 | 成长筛选计算 |
| 类别 | 基本面分析类（成长流派核心） |
| 类型 | `compute`（仅 L1，无 LLM） |
| 版本 | `v1.0`（事实 Schema 同步 `v1.0`） |
| 粒度 | `BATCH`：一次执行处理整池，内部分页读报告期窗口（`PAGE_SIZE=50`） |
| 所属流水线 | P1 S1（初筛排序的成长因子来源）/ S3；实现 `CalcGrowthScreenUnit` + `GrowthFactBuilder` |
| 输入 | `fina_indicator`（近 8 个报告期）、`cashflow`/`income`（合并报表同期）、`forecast`/`express`（最新披露） |

## ① 方法论来源

- 能力详案 7.2：成长 = 营收同比 + 扣非同比 + 增长加速度 + 盈利质量 + ROE；
- 流派：成长；S1 排序消费的是合成分 `growth_score`；
- 只产事实不打档位结论：`growth_score` 是配置化合成分（权重/上限进 `ScoringProperties`，
  S1 初筛与 S5 精排共用），不在事实里写「成长优秀/平庸」。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 主来源表 | `fina_indicator`（幂等键 `(ts_code, end_date)`；比率=%） |
| 辅助表 | `cashflow`/`income`（固定 `report_type='1'` 合并报表；金额=元）；`forecast`（业绩预告）；`express`（业绩快报） |
| 使用字段 | `roe, or_yoy, dt_netprofit_yoy`；`n_cashflow_act`；`n_income`；`type, p_change_min/max`；`yoy_net_profit` |
| 历史窗 | 报告期 `[tradeDate − 900 自然日, tradeDate]`（约 8 个季度），取每只标的尾部最多 8 期 |
| 取数方式 | 按池分页五条固定查询（`FinaIndicatorMapper`/`CashflowMapper`/`IncomeMapper`/`ForecastMapper`/`ExpressMapper`） |
| 缺失处理 | 无财务指标行 → `MISSING`；现金流/利润缺 → 盈利质量省略 + notes；绝不用 0 顶替缺失 |
| 禁止 | 远端取数、`LocalDate.now()`、写库 |

## ③ 计算规范

### 公式（单位：% 透传 Tushare 原始口径；比率 4 位）

1. `rev_yoy = 最新期 or_yoy`；`np_yoy = 最新期 dt_netprofit_yoy`；`roe = 最新期 roe`。
2. `acceleration = 本期 dt_netprofit_yoy − 上期 dt_netprofit_yoy`（缺上期省略）。
3. `ocf_np_ratio = n_cashflow_act / n_income`（与最新报告期同期的合并报表口径）；
   分母非正不适用（亏损期现金流质量无意义）。
4. **成长合成分**（0~1，4 位）：四分量截断归一后加权、缺分量重归一——
   `rev_yoy`（权重 0.3，cap=scoring.growth-rev-cap-pct）、`np_yoy`（0.3，cap 同上）、
   `acceleration`（0.2，[−cap,+cap] 线性映射到 [0,1]）、`roe`（0.2，cap= growth-roe-cap-pct）；
   分量 = clamp(v, 下限, cap)/cap（同比与 ROE 下限 0，加速度下限 −cap）。

### 输出事实表 Schema（`growth_fact` v1.0）

```json
{
  "ts_code": "000001.SZ",
  "trade_date": "20261126",
  "data_status": "ok",
  "growth": {
    "rev_yoy": {"value": 30.0, "unit": "pct"},
    "np_yoy": {"value": 15.0, "unit": "pct"},
    "acceleration": {"value": 3.0, "unit": "pct"},
    "ocf_np_ratio": {"value": 0.8, "unit": "ratio"},
    "roe": {"value": 14.0, "unit": "pct"},
    "growth_score": {"value": 0.7567, "unit": "ratio"}
  },
  "forecast_hint": {"type": "预增", "p_change_min": {"value": 20, "unit": "pct"},
                    "p_change_max": {"value": 40, "unit": "pct"}, "end_date": "20260930"},
  "express_hint": {"yoy_net_profit": {"value": 18, "unit": "pct"}, "end_date": "20260930"},
  "window": {"latest_end_date": "20260930", "periods": {"value": 3, "unit": "期"}},
  "notes": []
}
```

**指标路径**：`growth.rev_yoy`、`growth.np_yoy`、`growth.acceleration`、`growth.ocf_np_ratio`、
`growth.roe`、`growth.growth_score`、`forecast_hint.p_change_min|p_change_max`、
`express_hint.yoy_net_profit`。常量集中在 `GrowthFactSchema`。

## ④ 解读规范

不适用（compute 单元不产叙事）。`forecast_hint`/`express_hint` 是「披露提示」而非事实指标：
解释时必须注明是管理层预期/快报口径，与审计后财务指标区分。

## ⑤ 结构化输出契约

- 事实落 `unit_fact`：`data_status` 列取 `COMPLETE/DEGRADED/MISSING`；幂等键含 `run_id`；
- 下游 `facts_used` 只能引用上述指标路径，且必须携带同口径 `unit`；
- 本单元不产判断块。

## ⑥ 质量要求

1. **权重口径单一来源**：成长分上限/权重全部来自 `ScoringProperties`（S1/S5 共用）；
2. **数字可溯源**：每个数值是带单位的指标叶子；notes 不写数字；
3. **缺失显式化**：缺分量重归一必须留痕，不许静默；
4. **确定性**：同输入必同输出。

## ⑦ 失效与降级

| 场景 | data_status | 输出 | 下游行为 |
|---|---|---|---|
| 窗口内无财务指标行 | `MISSING` | 仅身份字段 + notes | S1 排序按缺因子重归一 |
| 最新报告期距今超过过期线 | `DEGRADED` | 全部可算指标 + note | 结论须注明财报停更 |
| 仅一期报告 | 附 note | 加速度省略；成长分重归一 | 同缺因子 |
| 现金流/利润同期缺行 | 附 note | `ocf_np_ratio` 省略 | 同缺因子 |
| 同期净利润非正 | 附 note | `ocf_np_ratio` 不适用 | 亏损期不比现金流质量 |
| 同比与 ROE 全部缺失 | 附 note | `growth_score` 省略 | 同缺因子 |

**与方案的三处偏差（更贴合镜像表实态，已冻结）**：

| # | 偏差 | 理由 |
|---|---|---|
| D1 | 盈利质量取自 `cashflow`+`income`（`fina_indicator` 镜像列无现金流） | 表契约如此；新增 `CashflowMapper`/`IncomeMapper` 固定 `report_type='1'` |
| D2 | 扣非占比不输出（镜像列无扣非净利绝对值） | 同比口径已由 `dt_netprofit_yoy` 承担；绝对值口径留给后续版本 |
| D3 | 新增 `forecast`/`express` 披露提示块 | 方案要求「forecast/express 最新披露」作输入，落地为非指标提示块 |

## ⑧ 测试要求

`src/test/java/.../capability/units/compute/CalcGrowthScreenUnitTest`（真实 SQLite + 真实 Mapper）：

| 用例 | 断言要点 |
|---|---|
| 正常三期（同比 30/15、加速度 3、OCF 0.8、ROE 14） | 成长分 0.7567 手算可核；forecast/express 提示在位；`COMPLETE` |
| 无财务指标行 | `MISSING`；无 growth 块 |
| 最新报告期过期 | `DEGRADED` + note 含「过期」 |
| 仅一期报告 | 加速度省略；成长分重归一 0.7958；note 含「重归一」 |
| 同期净利润非正 | OCF 比率省略 + note |
| 现金流缺行 | OCF 比率省略 + note；成长分不受影响 |
| 分页（pageSize=2，池 3 只） | 3 行、不重不漏、不跨页串数据 |
| 空池 / 窗口起点 | 空结果、`20261126→20240609` |
