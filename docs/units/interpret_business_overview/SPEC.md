---
unit_id: interpret_business_overview
version: v1.0
type: interpret
scope: PER_STOCK
category: 基本面分析类
pipeline: P1 / S3（全链路分析第一环）
status: implemented
since: 2026-11-30
---

# interpret_business_overview · 能力单元 Spec（v1.0）

> 上游：《核心能力体系设计详案》第 4 章单元表（`stock_first_look` skill 提炼）；框架范式：T8 模板。
> 本文只补「代码怎么落」与「文档没写死、实现必须选一个」的口径；口径变更 = 单元升版。

## 单元定义

| 项 | 值 |
|---|---|
| unit_id | `interpret_business_overview` |
| 名称 | 业务概况速览（单元6） |
| 类别 | 基本面分析类 |
| 类型 | `interpret`（L2，LLM + L3 五重校验） |
| 版本 | `v1.0` |
| 粒度 | `PER_STOCK`（S3 每标的执行） |
| 模型档位 | `fast` |
| 实现 | `capability/units/interpret/InterpretBusinessOverviewUnit` + `BusinessOverviewFactAssembler` |
| 资源 | `prompts/interpret_business_overview/v1.md`、`schema/interpret_business_overview-v1.json`、`schema/interpret_business_overview-v1.rules.json`（空集） |

## ① 方法论来源

- 参考 skill：`stock_first_look`（提炼六步流程中的主业识别、收入结构、主业变化三步；30 秒结论模板 →
  报告「结论先行」节；质量要求中的「全部数字可溯源」）；
- 明确不采纳：skill 的「交互式确认环节」——无人值守流水线无法交互，改由结论五档 + data_gaps 留痕。

## ② 输入数据契约

| 项 | 值 |
|---|---|
| 来源表 | `stock_basic`（画像：name/industry/area/market/list_date）、`fina_mainbz`（主营构成）、`stock_namechange`（改名史） |
| 取数方式 | 单标的只读 Mapper（`StockBasicMapper.selectProfile` / `FinaMainbzMapper` / `StockNamechangeMapper.selectByCode`） |
| 主营期次 | `trade_date`（含）之前**最近两个有披露的报告期**整块对比（先 `selectRecentPeriods` 取期次，再按期次整块取行，避免 LIMIT 切半期） |
| 主营占比 | 表内**无占比列**——top1/top3 占比、合计收入全部代码计算（`bz_sales / Σbz_sales`，bz_sales 非空行参与，负值行不进占比分子分母） |
| 缺失处理 | 无主营披露（银行等）→ `mainbz.status="missing"` + notes，不阻断；stock_basic 无档案 → 4003（编排缺陷） |
| 禁止 | 远端取数、`LocalDate.now()`（时间取 FactBundle.tradeDate）、把日期/期号写进报告正文 |

## ③ 计算规范（载荷装配）

数值一律是指标叶子 `{"value": x, "unit": y}`；亿元 = `bz_sales / 1e8`（2 位小数），占比 = 部分/合计 × 100（2 位小数），
上市年数 = `Period.between(list_date, trade_date).getYears()`（负值不输出）。

```json
{
  "stock_code": "000001.SZ",
  "trade_date": "20261127",
  "profile": {"name": "…", "industry": "…", "area": "…", "market": "…",
               "list_years": {"value": 26, "unit": "年"}},
  "namechange": {"rename_count": {"value": 2, "unit": "次"},
                  "history": [{"name": "曾用名"}]},
  "mainbz": {"status": "ok", "latest_period": "20260630", "prev_period": "20251231",
              "item_count_latest": {"value": 12, "unit": "个"},
              "total_sales_latest_yi": {"value": 963.85, "unit": "亿元"},
              "total_sales_prev_yi": {"value": 900.00, "unit": "亿元"},
              "top1_ratio_latest": {"value": 87.30, "unit": "pct"},
              "top1_ratio_prev": {"value": 80.00, "unit": "pct"},
              "top3_ratio_latest": {"value": 95.00, "unit": "pct"},
              "top3_ratio_prev": {"value": 92.00, "unit": "pct"},
              "top_items": {"top1": {"item": "利息收入", "sales_yi": {"value": 841.2, "unit": "亿元"},
                                     "ratio": {"value": 87.3, "unit": "pct"}}]},
  "notes": ["主营构成只有最近一期披露，无上期可比"]
}
```

- `top_items` 取收入降序**前 5**（`TOP_ITEMS_LIMIT` 冻结），标量键 `top1~top5`——
  刻意不用数组：正文溯源标记 `[[metric|value]]` 的指标路径词法不含方括号
  （`ReportNumberScanner.MARKER`，T8 冻结），`[0]` 写法会让标记失效、数字被误判裸数字；
- `namechange.history` 只带最近 5 条且**不含日期**（日期是背景，写进正文会被数字扫描判失败）；
- 路径前缀三组：`mainbz.` / `profile.` / `namechange.`（常量集中在 `BusinessOverviewFactSchema`）。

## ④ 解读规范

见 `prompts/interpret_business_overview/v1.md`（版本冻结）。要点：结论五档（清晰/较清晰/一般/较模糊/无法判断，
档位与 top1 占比档界挂钩但阈值数字不得写进正文）；报告四节（结论先行 / 主营业务与收入结构 /
主业构成变化与画像线索 / 反面证据与跟踪要点）；数字纪律 = 全部溯源标记；改名史只做定性线索。

## ⑤ 结构化输出契约

- 判断块（**维度级**，无 direction/thesis/key_levels——那是 T15 单元9 主判断的职责）：
  `{unit_id, unit_version, stock_code, trade_date, dimension="business", conclusion(五档),
  confidence(高中低), facts_used, logic_tags(受控词表), data_gaps, structured_summary}`；
- **structured_summary**（下游 `interpret_valuation` 口径适配的唯一依赖通道）：
  `main_business`（一句话，无数字）、`revenue_structure_top3`（item 原文 + ratio_pct 数值，≤3 条）、
  `profit_driver`（受控枚举 9 值）；
- 无主营披露时 `conclusion` 只能取「较模糊/无法判断」且 `confidence=低`（prompt 档位纪律）；
- **不产存档判断**：本单元在流水线编排中 `emitsJudgment=false`（判断存档层要求主判断形状），
  摘要经 PerStockExecutor 结构化摘要通道回灌 FactBundle。

## ⑥ 质量要求

1. 全部数字可溯源：占比必须代码算，模型只引用（`FactsUsageValidator` 名+值+单位三重比对兜底）；
2. 背景文本（公司名/行业/期号/改名日期）不得出现在报告正文（`ReportNumberScanner` 兜底）；
3. 结构化摘要不含编造内容：top3 必须来自 `mainbz.top_items` 原文与对应 ratio；
4. 词表越界即 L3 失败回喂重试。

## ⑦ 失效与降级

| 场景 | 行为 |
|---|---|
| 无 `fina_mainbz` 披露 | 正常解读，`mainbz.status=missing` + notes；结论限「较模糊/无法判断」 |
| 只有最近一期披露 | 上期占比指标省略 + notes「无上期可比」，不编造可比性 |
| `bz_sales` 部分行缺失/非正 | 缺失行不进分母；合计非正时该期占比不可比 + notes |
| `stock_basic` 无档案 | 抛 4003（编排缺陷，不静默降级） |
| L3 重试耗尽 / LLM 调用失败 | 模板机械降级（direction=neutral / 低 / 5 交易日），流水线不中断 |

## ⑧ 测试要求与黄金样本

`InterpretBusinessOverviewUnitTest`（真实 SQLite + 真实 Mapper + mock LLM + 真实校验链）：
两期主营逐数值可核 / 无主营 missing / 单期不编造可比性 / 缺失行不进分母 / 无档案 4003 /
端到端过五重校验 / 越界标签重试耗尽降级，共 7 例。

黄金样本：`src/test/resources/golden/interpret_business_overview/`（10 个，真实标的形态覆盖：
高聚焦 / 分散 / 一般 / 多次更名 / 无主营银行），回放验收见 `T14GoldenReplayIT`
（每样本 2 次取众数，漂移 ≤1 档占比 ≥80%，无 ≥2 档 / L3 失败）。

## ⑨ 偏差与版本说明

| # | 偏差/决策 | 理由 |
|---|---|---|
| D1 | `fina_mainbz` 无占比列 → 占比代码计算 | 数字纪律：模型自算必被 FactsUsageValidator 判篡改 |
| D2 | 新增常备指标 `profile.list_years` / `namechange.rename_count` | 保证无主营标的（银行）也至少有一条可溯源指标（facts_used ≥1 的 Schema 约束） |
| D3 | `top_items` 冻结前 5 条且用标量键 `top1~top5`（非数组） | 数组下标路径 `[i]` 不被溯源标记词法支持（真机生成时实证：所有带 `[0]` 的标记均被正文扫描判裸数字）；条数冻结保证回放稳定 |
| D4 | 词表新增 8 标签（主业聚焦/业务多元分散/主业模糊/增长加速/增长减速/盈利质量存疑/现金流质量恶化/毛利率承压，另含 负债压力上升/业绩预告预警 供单元7/8） | M3 归因未开始，无连续性问题；登记于 `logic_tags.json`（14 → 24 个） |
