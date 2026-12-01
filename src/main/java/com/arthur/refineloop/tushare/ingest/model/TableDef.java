package com.arthur.refineloop.tushare.ingest.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 一张 Tushare 数据表的完整元数据（不可变）。
 *
 * <p>签名严格对齐《T2~T5 开发协作契约》§5.1：T4 编排、运维 API、质量门都只依赖本记录暴露的访问器，
 * 不做任何硬编码表/列名的分支。
 *
 * @param tableName          物理表名（= db/schema.sql 表名，白名单校验用）
 * @param apiName            Tushare api_name（如 {@code stk_weekly_monthly}，一对多时两张表共用）
 * @param chineseName        中文名（前端展示）
 * @param group              分组
 * @param fields             逗号分隔的 fields 列串（与 schema 列逐列一致，顺序一致）
 * @param strategy           更新策略
 * @param writeMode          写入模式
 * @param idempotencyKeys    幂等键列（BLOCK_DELETE_INSERT 表为删除键列；全量替代表为空列表）
 * @param pageSize           单页行数（limit）
 * @param maxPages           最大翻页数（保护上限）
 * @param rateLimitPerMinute 官方限流（次/分钟，只读展示；实际限流阈值在 ratelimit.yml 留余量配置）
 * @param latestDateColumn   最新业务日期列（可为 {@code null}，如 sw_industry）
 * @param codeColumn         代码列（per-stock/per-index 代码来源；如 hk_hold=code、margin=exchange_id）
 * @param unitNote           单位口径短文本（前端抽屉展示；无特殊单位统一为 {@code "-"}）
 * @param options            特殊标记（不可变 Map；无特殊标记传 {@link Map#of()}；键与取值构造期白名单校验）
 */
public record TableDef(
        String tableName,
        String apiName,
        String chineseName,
        TableGroup group,
        String fields,
        IngestStrategy strategy,
        WriteMode writeMode,
        List<String> idempotencyKeys,
        int pageSize,
        int maxPages,
        int rateLimitPerMinute,
        String latestDateColumn,
        String codeColumn,
        String unitNote,
        Map<String, Object> options) {

    /** 合法 SQL 标识符（防注入兜底：注册表 fields 与所有动态拼 SQL 的标识符都必须匹配）。 */
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * options 键白名单（唯一登记处）：拼错或未登记的键在构造期即失败，杜绝「静默忽略」。
     * 新增键必须同步给出类型化取值器或在类注释说明纯文档语义。
     */
    private static final Set<String> KNOWN_OPTIONS = Set.of(
            "stock_status", "exchanges", "freq", "codeSource", "param", "paramSrc", "indexCodeLoop",
            "dedup", "special", "monthSliceDays", "disabledReason", "noDateParams");

    private static final Set<String> CODE_SOURCES = Set.of("index_basic", "sw_industry", "core_index");
    private static final String DEDUP_KEEP_LATEST_ANN = "keep_latest_ann_date";
    /** special 行为标记全集（与 {@code TableFetchers} 的行为分支一一对应，纯文档语义 + 防拼写）。 */
    private static final Set<String> SPECIALS = Set.of(
            "month_slices_offset_guard",          // stk_limit/share_float：月窗口切片防护
            "fina_mainbz_per_stock_full_history", // fina_mainbz：单股全历史（配合 noDateParams）
            "quarter_end",                        // disclosure_date：季度末窗口
            "offset_limit_fallback_per_stock",    // stock_suspend_d：offset 超限降级 per-stock
            "friday_window",                      // pledge_stat：周五窗口 + 前一天回补
            "single_page_recent_90d");            // report_rc：近 90 天单页
    /** 月窗口切片天数缺省值（8 天：单月 >10 万行的防护粒度）。 */
    private static final int DEFAULT_MONTH_SLICE_DAYS = 8;

    public TableDef {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("tableName 不能为空");
        }
        if (!SAFE_IDENTIFIER.matcher(tableName).matches()) {
            throw new IllegalArgumentException("tableName 不是合法标识符: " + tableName);
        }
        if (apiName == null || apiName.isBlank()) {
            throw new IllegalArgumentException("apiName 不能为空: " + tableName);
        }
        if (fields == null || fields.isBlank()) {
            throw new IllegalArgumentException("fields 不能为空: " + tableName);
        }
        if (group == null || strategy == null || writeMode == null) {
            throw new IllegalArgumentException("group/strategy/writeMode 不能为空: " + tableName);
        }
        if (pageSize <= 0 || maxPages <= 0) {
            throw new IllegalArgumentException("pageSize/maxPages 必须为正数: " + tableName);
        }
        if (rateLimitPerMinute <= 0) {
            throw new IllegalArgumentException("rateLimitPerMinute 必须为正数: " + tableName);
        }
        fields = fields.trim();
        List<String> keys = new ArrayList<>();
        if (idempotencyKeys != null) {
            for (String key : idempotencyKeys) {
                if (key == null || !SAFE_IDENTIFIER.matcher(key).matches()) {
                    throw new IllegalArgumentException("非法幂等键列: " + tableName + "." + key);
                }
                keys.add(key);
            }
        }
        idempotencyKeys = List.copyOf(keys);
        unitNote = (unitNote == null || unitNote.isBlank()) ? "-" : unitNote;
        options = (options == null || options.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(options));
        // 校验 fields 中每个列名合法（构造期即拦截任何动态拼接注入）
        for (String column : splitColumns(fields)) {
            if (!SAFE_IDENTIFIER.matcher(column).matches()) {
                throw new IllegalArgumentException("非法列名: " + tableName + "." + column);
            }
        }
        validateOptions(tableName, options);
    }

    /** options 键与取值的双重白名单校验：任何拼错、超范围、类型不符的配置启动即失败。
     *  必须用入参 map（紧凑构造器阶段实例字段尚未赋值，不能读 this.options）。 */
    private static void validateOptions(String tableName, Map<String, Object> opts) {
        for (String key : opts.keySet()) {
            if (!KNOWN_OPTIONS.contains(key)) {
                throw new IllegalArgumentException("未登记的 options 键: " + tableName + "." + key
                        + "（合法键: " + KNOWN_OPTIONS + "）");
            }
        }
        requireIn(tableName, opts, "codeSource", CODE_SOURCES);
        String dedup = str(opts, "dedup");
        if (dedup != null && !DEDUP_KEEP_LATEST_ANN.equals(dedup)) {
            throw new IllegalArgumentException("dedup 取值仅支持 " + DEDUP_KEEP_LATEST_ANN + ": "
                    + tableName + "." + dedup);
        }
        String special = str(opts, "special");
        if (special != null && !SPECIALS.contains(special)) {
            throw new IllegalArgumentException("special 取值仅支持 " + SPECIALS + ": "
                    + tableName + "." + special);
        }
        Object sliceDays = opts.get("monthSliceDays");
        if (sliceDays != null && parseMonthSliceDays(tableName, sliceDays) < 1) {
            throw new IllegalArgumentException("monthSliceDays 必须为正数: " + tableName);
        }
    }

    // ------------------------------------------------------------------ 类型化取值器
    // 所有 options 读取的唯一入口：键名字符串不出本类，消费方拿到的都是强类型值。

    /**
     * 每日增量编排是否默认启用：带 {@code disabledReason} 特殊标记的表默认停用（当前仅 hk_hold）。
     *
     * <p>运行期开关（sys_config 的 {@code ingest.daily.<table>}）由调用方覆盖本默认值。
     */
    public boolean dailyEnabledByDefault() {
        return !options.containsKey("disabledReason");
    }

    /**
     * 上游 API 是否不支持 start_date/end_date 参数（传了返回空集或不生效）：
     * 带 {@code noDateParams} 标记的表在 per-stock 拉取时只按 ts_code 全历史取数。
     */
    public boolean noDateParams() {
        return options.containsKey("noDateParams");
    }

    /** per-stock 上市状态循环（ONE_SHOT stock_basic），缺省 L/D/P。 */
    public List<String> stockStatuses() {
        return csvOption("stock_status", "L,D,P");
    }

    /** 交易日历交易所循环（ONE_SHOT trade_cal），缺省 SSE/SZSE。 */
    public List<String> exchanges() {
        return csvOption("exchanges", "SSE,SZSE");
    }

    /** 代码来源（per-stock/per-period 循环清单），空 = 全市场上市股票。 */
    public Optional<String> codeSource() {
        return Optional.ofNullable(stringOption("codeSource"));
    }

    /** 周月线频次参数（stk_weekly_monthly 一对多 api 分流用），空 = 不传。 */
    public Optional<String> freq() {
        return Optional.ofNullable(stringOption("freq"));
    }

    /** per-code 循环的 API 参数名（指数类接口用 index_code），缺省 ts_code。 */
    public String paramName() {
        String value = stringOption("param");
        return (value == null || value.isBlank()) ? "ts_code" : value;
    }

    /** 申万分类 src 参数（sw_industry），空 = 未注册。 */
    public Optional<String> paramSrc() {
        return Optional.ofNullable(stringOption("paramSrc"));
    }

    /** 财务表同键保留最新 ann_date 去重（income/balancesheet/cashflow）。 */
    public boolean dedupKeepLatestAnnDate() {
        return DEDUP_KEEP_LATEST_ANN.equals(stringOption("dedup"));
    }

    /** 大表月窗口切片防护（stk_limit 8 天 / share_float 逐日）。 */
    public boolean monthSlicesOffsetGuard() {
        return "month_slices_offset_guard".equals(stringOption("special"));
    }

    /** 月窗口切片天数，缺省 {@value #DEFAULT_MONTH_SLICE_DAYS}（构造期已校验为正数）。 */
    public int monthSliceDays() {
        Object value = options.get("monthSliceDays");
        return value == null ? DEFAULT_MONTH_SLICE_DAYS : parseMonthSliceDays(tableName, value);
    }

    // ------------------------------------------------------------------ 私有解析

    private String stringOption(String key) {
        Object value = options.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static void requireIn(String tableName, Map<String, Object> opts, String key, Set<String> allowed) {
        String value = str(opts, key);
        if (value != null && !allowed.contains(value)) {
            throw new IllegalArgumentException(key + " 取值仅支持 " + allowed + ": " + tableName + "." + value);
        }
    }

    private static String str(Map<String, Object> opts, String key) {
        Object value = opts.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int parseMonthSliceDays(String tableName, Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("monthSliceDays 必须是正整数: " + tableName + "." + value, e);
        }
    }

    private List<String> csvOption(String key, String fallback) {
        String value = stringOption(key);
        if (value == null || value.isBlank()) {
            value = fallback;
        }
        List<String> items = new ArrayList<>();
        for (String part : value.split(",")) {
            String item = part.trim().toUpperCase(Locale.ROOT);
            if (!item.isEmpty()) {
                items.add(item);
            }
        }
        return List.copyOf(items);
    }

    /**
     * fields 逗号切分后的不可变列名列表（顺序 = schema 列顺序）。
     *
     * <p>不缓存：调用方（写入器/编排）应在一次操作内只取一次，避免重复解析。
     */
    public List<String> columns() {
        return List.copyOf(splitColumns(fields));
    }

    private static List<String> splitColumns(String fields) {
        String[] parts = fields.split(",");
        List<String> columns = new ArrayList<>(parts.length);
        for (String part : parts) {
            String column = part.trim();
            if (!column.isEmpty()) {
                columns.add(column);
            }
        }
        return columns;
    }
}
