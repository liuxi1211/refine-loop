---
unit_id: screen_financial_redflag
version: v1.0
type: compute
scope: BATCH
category: 风险筛查类
pipeline: P1 / S2（硬伤剔除）
status: implemented
since: 2026-11-29
---

# screen_financial_redflag · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》第 7 章 S2 硬伤剔除与 7.3 降级矩阵；框架范式：《技术架构与模块设计》4.2.3。
> 口径变更 = 单元升版（详案 9.1）。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `screen_financial_redflag` |
| 名称 | 财务红旗筛查（硬伤剔除） |
| 类别 | 风险筛查类 |
| 类型 | `compute`（仅 L1，无 LLM） |
| 版本 | `v1.0`（事实 Schema 同步 `v1.0`） |
| 粒度 | `BATCH`：一次执行处理整池，内部分页（`PAGE_SIZE=50`） |
| 所属流水线 | P1 S2（把 ~800 剔到 ~30-50 的硬伤闸门）；实现 `ScreenFinancialRedflagUnit` + `RedFlagFactBuilder` |
| 输入 | `pledge_stat`、`share_float`、`fina_audit`、`fina_indicator`（近两期）、`stk_holdernumber`（近两期） |

## ① 方法论来源

- 能力详案 7 章：硬伤 = 一票否决型风险（质押爆仓、解禁抛压、审计非标、连续亏损、筹码散户化），
  与「打分排序」性质不同——本单元输出布尔判定，不参与排序；
- 语义铁律：**缺数据不是红旗**（那是 S0 数据门的职责），缺数据只能是「未检」。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 数据源 | 五张表逐页各读一次（`PledgeStatMapper`/`ShareFloatMapper`/`FinaAuditMapper`/`FinaIndicatorMapper`/`StkHolderNumberMapper`） |
| 窗口 | 质押/财务按新鲜度窗口（默认 400 自然日）取最新一期；审计 500 日；户数 200 日；解禁展望 `tradeDate+1 ~ +30 日`，覆盖率回看 400 日 |
| 阈值 | 全部来自 `screening.*`（质押 >40%、解禁合计 >10%、户数环比 >30%、连续 2 期扣非同比为负、审计白名单外） |
| 缺失处理 | 该源无有效数据 → 该项按未检处理（`coverage` 记 `missing`）+ notes 留痕 |
| 禁止 | 远端取数、`LocalDate.now()`、写库 |

## ③ 计算规范

### 五类红旗（阈值比较为严格大于）

| 类型 | 数据源 | 判定 |
|---|---|---|
| `PLEDGE_HIGH` | `pledge_stat` 最新一期 | `pledge_ratio > screening.pledge-max-ratio` |
| `SHARE_FLOAT_NEAR` | 展望窗口内 `share_float` | `sum(float_ratio) > screening.float-max-ratio`（多股东行合计） |
| `AUDIT_NON_STANDARD` | `fina_audit` 最新一期 | 意见与白名单**包含匹配**全不命中（空白意见=未检） |
| `CONSECUTIVE_DECLINE` | `fina_indicator` 最近 N 期 | 最近 `loss-streak-periods` 期 `dt_netprofit_yoy` 全部为负 |
| `HOLDER_NUM_SURGE` | `stk_holdernumber` 最近两期 | 环比增幅 `(今−昨)/昨×100 > screening.holder-num-growth-max-pct` |

### 覆盖与状态

- `coverage{}`：五源逐项 `checked`（该标的数据可检）/ `missing`（无有效数据，未检）；
- `data_status`：全部已检 `COMPLETE`；部分未检 `DEGRADED`；全部未检 `MISSING`（`passed` 仍输出，值为 true——零红旗不是「干净」而是「未判」，下游必须看 status）；
- `passed = red_flags 为空`（基于已检项）。

### 输出事实表 Schema（`redflag_fact` v1.0）

```json
{
  "ts_code": "000001.SZ",
  "trade_date": "20261126",
  "data_status": "ok",
  "passed": false,
  "red_flags": [
    {"type": "PLEDGE_HIGH", "data_date": "20260930", "detail": "质押比例超过阈值"}
  ],
  "coverage": {
    "pledge": "checked", "share_float": "checked", "audit": "checked",
    "fina_indicator": "checked", "holder_number": "checked"
  },
  "notes": []
}
```

布尔与字符串字段（`passed`/`type`/`detail`/`coverage`）不是指标叶子（无 `value/unit`），
不参与 L3「名+值+单位」比对；红旗列表可被 interpret 引用为筛除理由。

## ④ 解读规范

不适用（compute 单元不产叙事）。P1 编排读取 `passed` 做池收缩（T15 接线）；
interpret 引用红旗时必须携带 `data_date` 说明数据时点。

## ⑤ 结构化输出契约

- 事实落 `unit_fact`：`data_status` 列取 `COMPLETE/DEGRADED/MISSING`；幂等键含 `run_id`；
- 本单元不产判断块。

## ⑥ 质量要求

1. **一票否决可解释**：每条红旗带类型 + 数据日期 + 不含数字的说明；
2. **部分覆盖降级**（详案 7.3）：未检项显式留痕，判定只基于已检项；
3. **阈值全部可配置**：阈值调整不改单元版本；
4. **确定性**：同输入必同输出。

## ⑦ 失效与降级

| 场景 | data_status | 行为 |
|---|---|---|
| 五源全部无有效数据 | `MISSING` | 零红旗 + `passed=true`（未判语义），五项 coverage 全 missing |
| 部分源无有效数据 | `DEGRADED` | 该项未检 + notes；其余照判 |
| 审计意见字段空白 | 该项未检 | 空白不等于非标 |
| 上期户数为零/无效 | 该项未检 | 除零保护 |

**与方案的一处偏差（更贴合镜像表实态，已冻结）**：

| # | 偏差 | 理由 |
|---|---|---|
| D1 | 连续亏损用 `dt_netprofit_yoy` 同比代理（镜像列无扣非净利绝对值） | 「最近两期扣非净利 < 0」的绝对值口径无法落地；同比连续为负表达的同一风险方向，红旗类型命名为 `CONSECUTIVE_DECLINE` |

## ⑧ 测试要求

`src/test/java/.../capability/units/compute/ScreenFinancialRedflagUnitTest`（真实 SQLite + 真实 Mapper）：

| 用例 | 断言要点 |
|---|---|
| 五红旗全命中 | `passed=false`；五个类型齐；coverage 全 checked |
| 全部干净 | `passed=true`；无红旗 |
| 阈值边界（恰好在阈值） | 严格大于，全部不触发 |
| 质押缺数据 | `DEGRADED`；该项未检；其余照判 |
| 解禁有历史无未来 | 已检且无红旗（覆盖率与判定窗口分离） |
| 解禁整表无记录 | 未检 + note |
| 多源数据稀疏 | 逐源 coverage 如实；`DEGRADED` |
| 分页（pageSize=2，池 3 只） | 3 行、红旗不跨页串数据 |
| 空池 | 空结果 |
