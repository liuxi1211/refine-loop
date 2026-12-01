---
unit_id: interpret_fundamental_quality
version: v1.0
type: interpret
scope: PER_STOCK
category: 基本面分析类
pipeline: P1 / S3（全链路分析第二环）
status: implemented
since: 2026-11-30
---

# interpret_fundamental_quality · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》第 4 章单元表（`growth_quality_check` / `earnings-analysis` skill 提炼）；
> 框架范式：T8 模板。口径变更 = 单元升版。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `interpret_fundamental_quality` |
| 名称 | 财务质量解读（单元7） |
| 类别 | 基本面分析类 |
| 类型 | `interpret`（L2） |
| 版本 | `v1.0` |
| 粒度 | `PER_STOCK` |
| 模型档位 | `fast` |
| 实现 | `capability/units/interpret/InterpretFundamentalQualityUnit` + `FundamentalQualityFactAssembler` |
| 资源 | `prompts/interpret_fundamental_quality/v1.md`、`schema/interpret_fundamental_quality-v1.json`、`schema/interpret_fundamental_quality-v1.rules.json`（空集） |

## ① 方法论来源

- 参考 skill：`growth_quality_check`（完整提炼**增长质量三问**：真实性——现金流覆盖；可持续性——同比+加速度+ROE；
  风险——杠杆/毛利趋势/预告）与 `earnings-analysis` 的比率复用；
- 明确不采纳：电话会纪要、指引文本分析（无数据源，M2+ 事件单元范畴）。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 来源表 | `fina_indicator`（roe/or_yoy/dt_netprofit_yoy/grossprofit_margin/debt_to_assets）、`income`、`cashflow`、`balancesheet`（流动资产/流动负债）、`forecast`（业绩预告） |
| 窗口 | `[tradeDate − 3 自然年, tradeDate]` 的报告期（约 8~12 期），「最近两期」= 各表窗口尾部两行 |
| 报表口径 | 合并报表 `report_type='1'`（income/cashflow/balancesheet 同口径，混入单季/调整表会重复计数） |
| 现金流覆盖 | 取利润表与现金流量表**同报告期交集**的 `n_cashflow_act / n_income`（口径不一致的比值是编造）；分母 ≤0 不可比 + notes |
| 加速度 | `本期同比 − 上期同比`，代码计算（模型禁自算差值） |
| 缺失处理 | 任一数据块缺席 → 省略整块 + notes，不阻断；全缺席 → 结论限「弱/差」且 confidence=低 |
| 禁止 | 远端取数、`now()`、把报告期号/日期写进正文 |

## ③ 计算规范（载荷装配）

路径前缀四组：`growth.` / `quality.` / `risk.` / `forecast_hint.`（常量集中在 `FundamentalQualityFactSchema`）。
pct 2 位小数、ratio 2 位小数；`periods` 块登记各表最近期号（背景文本，不可引用）。

```json
{
  "growth": {"or_yoy_latest": {"value": 30.0, "unit": "pct"}, "or_yoy_prev": {"value": 25.0, "unit": "pct"},
              "or_yoy_accel": {"value": 5.0, "unit": "pct"},
              "np_yoy_latest": {"value": 15.0, "unit": "pct"}, "np_yoy_prev": {"value": 12.0, "unit": "pct"},
              "np_yoy_accel": {"value": 3.0, "unit": "pct"}, "roe_latest": {"value": 14.0, "unit": "pct"}},
  "quality": {"ocf_np_latest": {"value": 0.8, "unit": "ratio"}, "ocf_np_prev": {"value": 0.6, "unit": "ratio"},
               "gross_margin_latest": {"value": 28.0, "unit": "pct"}, "gross_margin_prev": {"value": 29.0, "unit": "pct"}},
  "risk": {"debt_ratio_latest": {"value": 50.0, "unit": "pct"}, "debt_ratio_prev": {"value": 45.0, "unit": "pct"},
            "current_ratio_latest": {"value": 1.5, "unit": "ratio"}, "current_ratio_prev": {"value": 2.0, "unit": "ratio"}},
  "forecast_hint": {"type": "预增", "change_min": {"value": 20.0, "unit": "pct"},
                     "change_max": {"value": 40.0, "unit": "pct"}},
  "periods": {"indicator_latest": "20260930", "indicator_prev": "20260630",
               "quality_latest": "20260930", "balancesheet_latest": "20260930", "forecast_end": "20260930"},
  "notes": ["…"]
}
```

- `forecast_hint.type` 是预告类型文本（背景）；`change_min/change_max` 是可引用指标；无预告整块缺席；
- 流动比率 = `total_cur_assets / total_cur_liab`（负债 ≤0 不输出）。

## ④ 解读规范

见 `prompts/interpret_fundamental_quality/v1.md`。要点：增长质量三问定档（优/良/中/弱/差五档，
组合纪律见 prompt：加速+真实+无风险=优；失速或含金量差二占其一=弱；多重风险叠加=差）；
报告五节（结论先行 / 真实性 / 可持续性 / 风险信号 / 反面证据与跟踪要点）。

## ⑤ 结构化输出契约

- 判断块形状同单元6（维度级，无主判断字段，`emitsJudgment=false`）；
- **structured_summary**（供 T15 单元9 消费，**形状对齐详案 6.3 的 fundamental_quality 输入**）：
  `revenue_yoy` / `dt_netprofit_yoy` / `roe`（数值，缺席可省略）、
  `grossprofit_margin_trend`（rising/stable/falling/unknown 受控枚举）、`redflag_items`（定性文本数组）。

## ⑥ 质量要求

1. 三问必须有事实回答：真实性引 `quality.ocf_np_*`、可持续性引 `growth.*`、风险引 `risk.*` / `forecast_hint.*`；
2. 加速度/覆盖比/流动比率一律代码算（模型禁自算差值与比值）；
3. 数据缺席必须进 data_gaps，不得用「数据正常」掩盖（notes 同步进 prompt）；
4. 词表越界即 L3 失败。

## ⑦ 失效与降级

| 场景 | 行为 |
|---|---|
| `fina_indicator` < 2 期 | growth 只留最新 ROE（有则留）+ notes；加速度/毛利率/负债率缺席 |
| 利润表与现金流量表无同报告期交集 | `quality` 无覆盖比 + notes；毛利率仍可独立输出 |
| 分母非正（净利/流动负债 ≤0） | 对应指标不可比 + notes |
| 全部财务数据缺席 | 三块全省 + notes；结论限「弱/差」且 confidence=低 |
| L3 重试耗尽 / 调用失败 | 模板机械降级 |

## ⑧ 测试要求与黄金样本

`InterpretFundamentalQualityUnitTest`（8 例）：三期三问逐数值可核（加速度 5/3、覆盖比 0.8/0.6、
流动比率 2.0→1.5、预告区间）/ 无任何财务数据留痕 / 单期保留 ROE 不编造加速度 / 无交集不编造覆盖比 /
端到端过五重校验 / 编造指标重试耗尽降级。

黄金样本：`golden/interpret_fundamental_quality/`（10 个，形态覆盖：加速 / 减速 / 低含金量 / 高杠杆 /
有业绩预告），回放验收同单元6（`T14GoldenReplayIT`）。

## ⑨ 偏差与版本说明

| # | 偏差/决策 | 理由 |
|---|---|---|
| D1 | 负债风险用 `fina_indicator.debt_to_assets`（趋势）+ balancesheet 流动比率（水平）双口径 | 详案输入含 balancesheet；杠杆趋势与流动性水平是互补口径，纯 total_liab 绝对值无判断价值 |
| D2 | 现金流覆盖比取**同报告期交集**而非「各自最新期相除」 | 利润表与现金流量表披露节奏可能错位，错位相除 = 编造口径 |
| D3 | `FinaIndicatorMapper` 新增 `selectQualityWindow`（单标的宽查询）而不改批量 `selectWindow` | S1 批量热路径不需要毛利率/负债率列，宽查询留在 S3 单标路径 |
| D4 | structured_summary 数值键缺席可省略（不做 required） | 全缺席标的不能逼模型填 0（那是编造） |
