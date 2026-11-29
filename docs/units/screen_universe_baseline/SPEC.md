---
unit_id: screen_universe_baseline
version: v1.0
type: compute
scope: BATCH
category: 风险筛查类
pipeline: P1 / S1 末尾（serial 初筛：硬过滤 + 排序）
status: implemented
since: 2026-11-29
---

# screen_universe_baseline · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》第 7 章 S1（初筛 ~5000 → ~800）与 7.2 因子子集；
> 框架范式：《技术架构与模块设计》4.2.3。口径变更 = 单元升版（详案 9.1）。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `screen_universe_baseline` |
| 名称 | 全市场初筛基线（硬过滤 + 初筛排序） |
| 类别 | 风险筛查类 |
| 类型 | `compute`（仅 L1，无 LLM） |
| 版本 | `v1.0`（事实 Schema 同步 `v1.0`） |
| 粒度 | `BATCH`：一次执行处理整池；维表按池分页（`PAGE_SIZE=50`），当日横截面单日一次读取 |
| 所属流水线 | P1 **S1 末尾 serial 阶段**（方案拍板）：消费同 run 的趋势/成长/估值事实，必须等并行阶段落库后执行 |
| 实现 | `ScreenUniverseBaselineUnit` + `BaselineFactBuilder` |
| 输入 | `stock_basic`、`daily`（当日）、`daily_basic`（当日）、`stock_suspend_d`、`unit_fact`（同 run 三单元事实） |

## ① 方法论来源

- 能力详案 7 章：初筛 = 硬过滤（可投资性门槛，一票否决）+ 因子排序（把 ~800 的池按
  流动性/趋势/成长/估值排成可用的优先级）；
- 可解释铁律：排序分必须给出逐因子得分明细（`score_detail`），下游/人能回答「它为什么排第一」。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 硬过滤数据源 | `stock_basic`（name/list_status/list_date）、`stock_suspend_d`（当日停牌）、`daily`（当日 amount）、`daily_basic`（当日 circ_mv） |
| 排序数据源 | 同 run `unit_fact`：`calc_trend_strength.rs_percentile`、`calc_growth_screen.growth_score`、`calc_valuation_percentile.percentile_3y.pe_ttm`（反向） |
| 阈值 | 全部来自 `screening.*`（成交额 ≥3000 万、流通市值 ≥20 亿、上市 ≥365 自然日）；权重来自 `scoring.*`（S1 与 S5 同源） |
| 读取面 | 停牌清单/成交额/流通市值：单日全市场横截面一次读取后按池过滤（同 ValuationIndustryBaseline 先例）；同 run 事实一次读入 |
| 缺失处理 | 行情/维表缺行 → 过滤无法验证 → **保守剔除**（passed=false）+ notes；缺同 run 事实 → 缺因子重归一 |
| 禁止 | 远端取数、`LocalDate.now()`、写库、跨单元直接调用（只读 `unit_fact` 表，能力单元互不依赖） |

## ③ 计算规范

### 硬过滤（任一不过 → `passed=false`，不参与打分）

| 过滤键 | 判定 |
|---|---|
| `st` | 名称含 `ST`/`退`（大小写不敏感）或 `list_status != 'L'` |
| `suspended` | 当日 `stock_suspend_d` 有 `suspend_type='S'` 记录 |
| `list_age` | `tradeDate − list_date ≥ screening.min-list-age-days`（「250 交易日」的自然日近似） |
| `amount` | 当日成交额（千元→万元）≥ `screening.min-amount-wan` |
| `circ_mv` | 当日流通市值（万元→亿元）≥ `screening.min-circ-mv-yi` |

数据缺失导致无法验证的过滤项一律按**不通过**处理（保守剔除），`data_status` 降为
`DEGRADED` 并留 notes——初筛宁可错杀，错杀在后续阶段可恢复，漏放不可。

### 初筛排序（仅通过者）

因子横截面归一到 0~1：

| 因子 | 归一 |
|---|---|
| `amount` | 通过者池内 min-max 标准化（无法区分时不参与） |
| `trend` | `rs_percentile / 100` |
| `growth` | `growth_score`（0-1 原样） |
| `valuation` | `1 − pe 分位 / 100`（低估值反向得高分） |

`rank_score = Σ(wᵢ × factorᵢ) / Σwᵢ`（只对可得因子求和，缺因子重归一）；
权重来自 `scoring.weight-*`，版本号 `weight_version` 落进 `score_detail`。

### 同 run 事实读取

`UnitFactMapper.selectByRunId(runId, tradeDate)` 一次读入；同 `(unit_id, ts_code)` 多版本
（重跑）取 `id` 最大的一行（只追加语义下最后写入的最新）；payload 解析失败按缺因子处理（不抛异常）。

### 输出事实表 Schema（`baseline_fact` v1.0）

```json
{
  "ts_code": "000001.SZ",
  "trade_date": "20261126",
  "data_status": "ok",
  "passed": true,
  "rank_score": {"value": 0.55, "unit": "ratio"},
  "score_detail": {
    "weight_version": "v1.0",
    "amount": {"value": 0.0, "unit": "ratio"},
    "trend": {"value": 0.8, "unit": "ratio"},
    "growth": {"value": 0.6, "unit": "ratio"},
    "valuation": {"value": 0.8, "unit": "ratio"}
  },
  "filters": {"st": true, "suspended": true, "list_age": true, "amount": true, "circ_mv": true},
  "notes": []
}
```

`filters{}` 的布尔语义 =「该过滤项是否通过」；未通过者不产出 `rank_score`/`score_detail`。

## ④ 解读规范

不适用（compute 单元不产叙事）。P1 编排（T15）读取 `passed` 做池收缩、按 `rank_score` 截断
~800 量级；interpret/报告引用排序时必须带上 `score_detail` 逐因子明细。

## ⑤ 结构化输出契约

- 事实落 `unit_fact`：幂等键含 `run_id`；池内每只标的必有一行（含被剔除者）；
- 本单元不产判断块。

## ⑥ 质量要求

1. **可解释**：排序分必须带 `score_detail` 与 `weight_version`；
2. **口径同源**：权重与成长分口径全部来自 `scoring.*`（S1 与 S5 共用，禁止两套配置）；
3. **保守剔除**：无法验证的过滤项按不通过处理并留痕；
4. **确定性**：分页不影响归一与分位（横截面边界在全池上计算）。

## ⑦ 失效与降级

| 场景 | data_status | 行为 |
|---|---|---|
| 当日行情/维表缺行 | `DEGRADED` | 对应过滤项按不通过 + note（保守剔除） |
| 同 run 无任何事实 | `DEGRADED` | 通过硬过滤但 `rank_score` 不输出 + note |
| 缺部分因子 | `DEGRADED` | 重归一 + note；`score_detail` 只含可得因子 |
| 单元事实 payload 解析失败 | 附 note | 该因子按缺失处理（不抛异常） |
| 全部硬过滤数据缺失 | `DEGRADED` | `passed=false`（保守）+ 逐项 note |

## ⑧ 测试要求

`src/test/java/.../capability/units/compute/ScreenUniverseBaselineUnitTest`（真实 SQLite + 真实 Mapper）：

| 用例 | 断言要点 |
|---|---|
| 全池扫描（7 只：2 通过 + ST/停牌/次新/小额/小市值） | 过滤明细逐项可核；GOOD 排序分 0.55、BIG 0.80（amount 归一 0/1）；`weight_version` 落 `score_detail`；未通过者无排序分 |
| 缺行情 | 保守剔除 + `DEGRADED` + note 含「无法验证」 |
| 缺因子重归一（只有趋势） | 排序分 = 趋势值；note 含「重归一」；detail 无 growth |
| 无任何同 run 事实 | 通过硬过滤但无排序分 + note 含「全部因子缺失」 |
| 同单元多版本事实 | 取 id 最大（最新）一行 |
| 空 runId | 缺因子降级，不报错 |
| 分页（pageSize=1） | 与整池结果一致 |
| 空池 | 空结果 |
