package com.arthur.refineloop.capability.units.interpret;

/**
 * {@code interpret_business_overview} 的事实载荷契约：指标路径、单位口径、结论档位与枚举常量。
 *
 * <p><b>指标叶子规则</b>与 compute 事实一致（{@code {"value": x, "unit": "y"}}，{@code FactMetrics}
 * 摊平后路径形如 {@code mainbz.top1_ratio_latest}）；本单元的指标全部由代码计算（占比、上市年数等），
 * 模型只允许引用、禁止自算。payload 里的纯文本（公司名称、行业、报告期号）是背景上下文——
 * 不是指标、不可被 {@code facts_used} 引用，正文里也禁止出现（日期与文本数字会被正文数字扫描判失败）。
 *
 * <p><b>为什么占比必须代码算</b>：{@code fina_mainbz} 镜像表没有占比列，模型心算
 * {@code bz_sales / Σbz_sales} 既违反「禁止自行计算」的数字纪律，也过不了
 * {@code FactsUsageValidator} 的数值硬比对——所以最近/上一期的 top1/top3 占比、合计收入
 * 全部在 {@link BusinessOverviewFactAssembler} 里算成指标叶子。
 */
public final class BusinessOverviewFactSchema {

    /** 单元 id（与注解、prompt 资源目录名一致）。 */
    public static final String UNIT_ID = "interpret_business_overview";

    /** 单元版本。 */
    public static final String VERSION = "v1.0";

    /* ---------------- 指标路径（FactMetrics 摊平后的引用名） ---------------- */

    /** 上市年数（整数年，永远可引用——保证无主营构成披露的标的也至少有一条可溯源指标）。 */
    public static final String PROFILE_LIST_YEARS = "profile.list_years";
    /** 历史更名次数（次）。 */
    public static final String NAMECHANGE_COUNT = "namechange.rename_count";

    /** 最近披露期的主营项目行数（个）。 */
    public static final String MAINBZ_ITEM_COUNT = "mainbz.item_count_latest";
    /** 最近披露期主营收入合计（亿元）。 */
    public static final String MAINBZ_TOTAL_SALES_LATEST = "mainbz.total_sales_latest_yi";
    /** 上一披露期主营收入合计（亿元）。 */
    public static final String MAINBZ_TOTAL_SALES_PREV = "mainbz.total_sales_prev_yi";
    /** 最近期第一大主营占比（pct）。 */
    public static final String MAINBZ_TOP1_RATIO_LATEST = "mainbz.top1_ratio_latest";
    /** 上一期第一大主营占比（pct）。 */
    public static final String MAINBZ_TOP1_RATIO_PREV = "mainbz.top1_ratio_prev";
    /** 最近期前三大主营合计占比（pct）。 */
    public static final String MAINBZ_TOP3_RATIO_LATEST = "mainbz.top3_ratio_latest";
    /** 上一期前三大主营合计占比（pct）。 */
    public static final String MAINBZ_TOP3_RATIO_PREV = "mainbz.top3_ratio_prev";
    /** 最近期主营构成前五条的键前缀（{@code mainbz.top_items.top1.sales_yi / .ratio}，收入降序 top1~top5）。
     * <p>刻意用标量键而非数组：正文溯源标记 {@code [[metric|value]]} 的指标路径不含方括号
     * （{@code ReportNumberScanner.MARKER} 的词法约束，T8 冻结不改），数组写法 {@code [0]} 会让
     * 标记无法被识别、数字被误判裸数字。 */
    public static final String MAINBZ_TOP_ITEMS_PREFIX = "mainbz.top_items";

    /* ---------------- 单位口径 ---------------- */

    /** 百分数口径（0~100，占比）。 */
    public static final String UNIT_PCT = "pct";
    /** 金额口径：亿元（{@code bz_sales} 为元，除以 1e8）。 */
    public static final String UNIT_YI_YUAN = "亿元";
    /** 计数口径（次/个/年）。 */
    public static final String UNIT_COUNT = "次";
    /** 年数口径。 */
    public static final String UNIT_YEARS = "年";
    /** 条目数口径。 */
    public static final String UNIT_ITEMS = "个";

    /* ---------------- payload 内的 mainbz.status 取值 ---------------- */

    /** 主营构成有披露。 */
    public static final String MAINBZ_STATUS_OK = "ok";
    /** 无主营构成披露（如银行等部分行业不披露该接口），data_gaps 必须标注。 */
    public static final String MAINBZ_STATUS_MISSING = "missing";

    /* ---------------- conclusion 五档（主业清晰度） ---------------- */

    public static final String CONCLUSION_CLEAR = "清晰";
    public static final String CONCLUSION_FAIRLY_CLEAR = "较清晰";
    public static final String CONCLUSION_AVERAGE = "一般";
    public static final String CONCLUSION_FAIRLY_VAGUE = "较模糊";
    public static final String CONCLUSION_UNDETERMINABLE = "无法判断";

    /* ---------------- structured_summary.profit_driver 受控枚举（供单元8 口径适配） ---------------- */

    public static final String[] PROFIT_DRIVERS = {
            "收入规模驱动", "成本优势", "品牌溢价", "技术壁垒", "量价齐升", "特许经营", "业务多元均衡", "其他", "无法判断"
    };

    /** top_items_latest 保留的最大条数（收入降序前 5；路径含下标，条数冻结才能保证回放稳定）。 */
    public static final int TOP_ITEMS_LIMIT = 5;

    private BusinessOverviewFactSchema() {
    }
}
