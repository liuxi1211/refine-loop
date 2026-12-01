---
unit_id: interpret_valuation
version: v1.0
type: interpret
scope: PER_STOCK
category: 基本面分析类
pipeline: P1 / S3（全链路分析第三环）
status: implemented
since: 2026-11-30
---

# interpret_valuation · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》5.5~5.7（valuation_snapshot skill 提炼）；框架范式：T8 模板；
> 上游事实：`calc_valuation_percentile`（T9，SPEC ③ 输出形状）。口径变更 = 单元升版。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `interpret_valuation` |
| 名称 | 估值水平解读（单元8） |
| 类别 | 基本面分析类 |
| 类型 | `interpret`（L2） |
| 版本 | `v1.0` |
| 粒度 | `PER_STOCK` |
| 模型档位 | `fast` |
| 实现 | `capability/units/interpret/InterpretValuationUnit`（无独立装配器：载荷 = 双上游事实拼装） |
| 资源 | `prompts/interpret_valuation/v1.md`、`schema/interpret_valuation-v1.json`、`schema/interpret_valuation-v1.rules.json`（空集） |

## ① 方法论来源

- 参考 skill：`valuation_snapshot`（提炼 Step 1 口径选择、Step 4 预期解读、重估触发、5 条质量要求全量）；
- 明确不采纳：交互式确认当前口径 → 由 prompt 步骤 1 结合单元6 摘要自动适配。

## ② 输入契约（双上游，interpret 单元间唯一依赖通道）

| 上游 | 来源 | 挂载键 | 可否被 facts_used 引用 |
|---|---|---|---|
| 估值事实 | 本 run 的 `calc_valuation_percentile` FactResult.payload（含 `{value,unit}` 叶子） | `valuation_fact`（指标路径前缀 `valuation_fact.`） | 可（唯一） |
| 业务摘要 | 结构化摘要通道的 `interpret_business_overview` FactResult（structured_summary） | `business_summary` | 否（定性上下文，禁引用） |
| 摘要缺席 | — | `notes` 留痕 | 口径适配退回默认 PE，data_gaps 必须说明 |

硬约束：估值事实缺失或**零指标**（`data_status=missing`）→ 抛 4003 快速失败——L3 链
（facts_used ≥1）注定通不过，省掉 3 次必然失败的 LLM 调用。

## ③ 解读规范（详案 5.5 四步，顺序不可换）

1. **口径适配**：结合 `business_summary` 业务特征选主口径（盈利驱动 PE / 高增长未稳定 PS / 资产属性 PB）；
   `loss_ratio_3y > 0.30` → PE 标注不适用，改 PS/PB 主口径（详案 5.7）；
2. **位置判断**：历史分位 + 同业相对位置 → 五档（明显偏低/偏低/合理/偏高/明显偏高）；
   必须引用 `window.sample_days` 讲清窗口边界；
   亏损占比 > 0.10（未达不适用线）或窗口不足 → 结论降级说明 + 低置信度；
   主口径分位缺席（窗口不足/全亏损）→ 只能「合理」+ 低置信度；
3. **预期解读**：当前价格隐含的增长/盈利假设，哪些变量失手最易压缩估值（定性）；
4. **重估触发**：未来最可能改变估值水平的事件类型（进 structured_summary）。

禁止事项（prompt 硬性）：不得出现「买入/卖出/增持/减持」字样；不得脱离事实表数字抒情；
`business_summary` 的内容与数字不得出现在正文。

## ④ 结构化输出契约

- 判断块形状同单元6/7（维度级，无主判断字段，`emitsJudgment=false`）；
- `facts_used.metric` 一律 `valuation_fact.` 前缀（Schema pattern 硬约束），单位口径
  `倍/pct/ratio/亿元/交易日` 与上游叶子一致；
- **structured_summary**（供 T15 单元9 消费）：`main_metric`（PE/PS/PB 受控枚举）、
  `position`（五档，prompt 要求与 conclusion 一致）、`revaluation_triggers`（定性事件数组 ≥1 条）。

## ⑤ 质量要求（详案 5.6 全量）

1. 先选对口径，再谈高低；
2. 结论必须回到经营与预期，不停留在数字表层；
3. 所有数字可溯源（L3 三重比对 + 正文数字扫描兜底）；
4. 结论五档枚举，禁止越界表述。

## ⑥ 失效与降级

| 场景 | 行为 |
|---|---|
| 估值事实缺失（本 run 无该单元事实） | 4003 快速失败（编排缺陷） |
| 估值事实 `data_status=missing`（零指标） | 4003 快速失败（省 3 次必败调用）——**偏差 D1** |
| `data_status=degraded`（窗口不足两年） | 有当前值等可引用指标 → 正常解读但必须降级说明 + confidence=低；分位缺席 |
| 亏损占比 > 30% | PE 不适用，改 PS/PB 主口径 |
| 亏损占比 10%~30% | 结论降级说明 |
| 业务摘要缺席 | 不阻断；退默认 PE 口径 + notes + data_gaps |
| L3 重试耗尽 / 调用失败 | 模板机械降级 |

## ⑦ 测试要求与黄金样本

`InterpretValuationUnitTest`（6 例）：双上游载荷拼装 / 摘要缺席留痕不阻断 / 事实缺失 4003 /
零指标 4003 快速失败 / 端到端过五重校验（估值事实 + 摘要都进 prompt）/ 越界标签降级。

黄金样本：`golden/interpret_valuation/`（10 个 = 单元6 同标的 × 真实估值事实（compute 单元
按单标的池实跑）× 单元6 生成摘要），回放验收同前。

## ⑧ 偏差与版本说明

| # | 偏差/决策 | 理由 |
|---|---|---|
| D1 | `data_status=missing` → 4003 快速失败而非「interpret 仍执行 + 降级存档」（详案 5.7 原文） | 零指标载荷下 facts_used≥1 的 L3 约束不可满足，LLM 必然 3 连败；快速失败把结果表达为 run_item FAILED（编排层留痕），成本行为更优 |
| D2 | `position` 与 conclusion 的一致性靠 prompt 约束（Schema 无法表达跨字段等值） | 不引入自定义 JudgmentRule（M1 规则注册表为空，主判断特有规则属 T15） |
| D3 | `business_summary` 以定性上下文喂入且禁引用 | 其内容无 `{value,unit}` 叶子，无法参与三重比对；引用即编造 |
