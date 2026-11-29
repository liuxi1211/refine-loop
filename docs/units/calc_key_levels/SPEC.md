---
unit_id: calc_key_levels
version: v1.0
type: compute
scope: BATCH
category: 技术分析类
pipeline: P1 / S3（判断参考）
status: implemented
since: 2026-11-29
---

# calc_key_levels · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》§9 Spec D（关键档位与风控位）；框架范式：《技术架构与模块设计》4.2.3。
> 本文只补「代码怎么落」与「文档没写死、实现必须选一个」的口径；口径变更 = 单元升版（详案 9.1）。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `calc_key_levels` |
| 名称 | 关键档位与风控位计算 |
| 类别 | 技术分析类（通用层） |
| 类型 | `compute`（仅 L1，无 LLM） |
| 版本 | `v1.0`（事实 Schema 同步 `v1.0`） |
| 粒度 | `BATCH`：一次执行处理整个标的池，内部分页读日线（`PAGE_SIZE=50`） |
| 所属流水线 | P1 S1（可选信号）/ S3（判断参考）；实现 `CalcKeyLevelsUnit` + `KeyLevelsFactBuilder` |
| 输入 | `daily`（未复权 OHLC + 昨收，130 个自然日窗口 ≈ 88 个交易日） |

## ① 方法论来源

- 能力详案 §9：档位/止损是**交易执行口径**，不是分析口径——支撑阻力来自真实盘面价格，
  止损来自波动率（ATR）而非主观百分比；
- 明确不采纳：复权修正。`calc_trend_strength` 用后复权（收益口径），本单元刻意用未复权
  （挂单口径）——两者口径相反是有意为之，payload 用 `price_basis` 显式声明。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 主来源表 | `daily`（幂等键 `(ts_code, trade_date)`；价格=元，amount=千元） |
| 使用字段 | `open, high, low, close, pre_close`（`amount` 本单元不用） |
| 历史窗 | `[tradeDate − 130 自然日, tradeDate]`，约 88 个交易日 |
| 取数方式 | 按池分页，`DailyMapper.selectWindow`（`ts_code IN (...)` + 日期区间，按 `(ts_code, trade_date)` 升序） |
| 缺失处理 | 窗口缺行 → `MISSING`，**禁止沿用更早的档位**（除权除息会让旧档位失真） |
| 禁止 | 远端取数、`LocalDate.now()`、写库、使用复权因子（刻意不复权） |

## ③ 计算规范

窗口起点用自然日减法（`tradeDate − 130`），不数交易日（不依赖 trade_cal 回填），
实际覆盖由 `window.sample_days` 如实记录。

### 公式

1. **20 日高低点**：`support_20d = min(low[近20日])`，`resistance_20d = max(high[近20日])`（未复权，保留 4 位）。
2. **ATR14**：`TR = max(high−low, |high−pre_close|, |low−pre_close|)`（缺昨收退化为 `high−low`）；
   `atr14 = mean(TR[近14日])`（简单平均，不用 Wilder 递归——可单测、可解释，窗口内确定性）。
3. **止损价**：`stop_loss_2atr = close − 2 × atr14`；**边界豁免**：结果 ≤ 0（现价不高于两倍 ATR）
   时不输出该指标并写 notes——负止损价没有风控意义（详案 §9 豁免口径）。
4. **波动收缩区间**：`contraction.low = min(low[近10日])`，`contraction.high = max(high[近10日])`。

### 输出事实表 Schema（`key_levels_fact` v1.0）

数值一律是指标叶子 `{"value": …, "unit": …}`；价格单位 `元`，窗口单位 `交易日`。

```json
{
  "ts_code": "000001.SZ",
  "trade_date": "20261126",
  "data_status": "ok",
  "price_basis": "unadjusted",
  "levels": {
    "support_20d": {"value": 10.10, "unit": "元"},
    "resistance_20d": {"value": 11.29, "unit": "元"}
  },
  "volatility": {
    "atr14": {"value": 1.00, "unit": "元"},
    "stop_loss_2atr": {"value": 8.79, "unit": "元"}
  },
  "contraction": {
    "low": {"value": 10.20, "unit": "元"},
    "high": {"value": 11.29, "unit": "元"}
  },
  "window": {"sample_days": {"value": 80, "unit": "交易日"}},
  "notes": []
}
```

**指标路径**：`levels.support_20d`、`levels.resistance_20d`、`volatility.atr14`、
`volatility.stop_loss_2atr`、`contraction.low`、`contraction.high`、`window.sample_days`。
常量集中在 `KeyLevelsFactSchema`。

**省略规则**：某指标不可算时整块/整键省略（`volatility` 在 TR 不足 14 个时整块省略）；
`payload` 不允许 null 值。

## ④ 解读规范

不适用（compute 单元不产叙事）。下游（interpret/判断块）引用档位时必须携带
`price_basis=unadjusted` 口径——与后复权序列混用会算出错误的幅度。

## ⑤ 结构化输出契约

- 事实落 `unit_fact`：`data_status` 列取 `COMPLETE/DEGRADED/MISSING`
  （`payload.data_status` 取 `ok/degraded/missing`）；幂等键含 `run_id`，只追加不覆盖；
- 下游 `facts_used` 只能引用上述指标路径，且必须携带同口径 `unit`；
- 本单元不产判断块。

## ⑥ 质量要求

1. **价格可挂单**：全部价格未复权，与盘面一致；
2. **数字可溯源**：每个数值是带单位的指标叶子；notes 不写数字（窗口大小由 `window.sample_days` 承担）；
3. **确定性**：同输入必同输出；页大小不影响结果。

## ⑦ 失效与降级

| 场景 | data_status | 输出 | 下游行为 |
|---|---|---|---|
| 窗口内日线缺行 / 收盘缺失 | `MISSING` | 仅身份字段 + notes | interpret 标注「数据异常」 |
| 行数 < 20（20 日高低点不可算） | `MISSING` | 仅身份字段 + notes | 同上 |
| 行数 < 60（不足满窗） | `DEGRADED` | 基于实际窗口的档位 + notes | 结论须注明窗口不足 |
| 现价 ≤ 两倍 ATR | `COMPLETE`（附 note） | `stop_loss_2atr` 省略 | 风控位不可用，按豁免口径处理 |
| TR 样本不足 14 个 | 附省略 | `volatility` 整块省略 | 止损不可算 |

## ⑧ 测试要求

`src/test/java/.../capability/units/compute/CalcKeyLevelsUnitTest`（真实 SQLite + 真实 Mapper）：

| 用例 | 断言要点 |
|---|---|
| 正常窗口（80 根，等差收盘） | support/resistance = 10.10/11.29；ATR=1.00；止损=8.79；收缩区间 10.20/11.29；`COMPLETE` |
| TR 含跳空（昨收口径） | 最后一天 TR 取高开幅度，ATR 手算可核 |
| 边界豁免（振幅 ±30） | ATR=60；止损省略 + note 含「边界豁免」；`COMPLETE` |
| 不足满窗（40 根） | `DEGRADED`；sample_days=40；support=9.70；note 含「不足满窗」 |
| 窗口过短（15 根） | `MISSING`；无 levels/volatility/contraction/window 块 |
| 整段缺行 | `MISSING`；不沿用历史档位 |
| 分页（pageSize=2，池 5 只） | 5 行、不重不漏、不跨页串数据 |
| 空池 / 窗口起点 / 非法页大小 | 空结果、`20261126→20260719`、`20240301→20231023`、构造期拒绝 |
