package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.capability.runtime.CapabilityErrorCode;
import com.arthur.refineloop.data.entity.FinaMainbzEntity;
import com.arthur.refineloop.data.entity.StockBasicEntity;
import com.arthur.refineloop.data.entity.StockNamechangeEntity;
import com.arthur.refineloop.data.mapper.FinaMainbzMapper;
import com.arthur.refineloop.data.mapper.StockBasicMapper;
import com.arthur.refineloop.data.mapper.StockNamechangeMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务速览单元的事实载荷装配器：维表 + 主营构成 → 喂给模型的裁剪事实。
 *
 * <p><b>为什么不是直接把表行 JSON 丢给模型</b>：{@code fina_mainbz} 镜像表没有占比列，模型自算
 * 占比必然违反数字纪律且过不了 L3 数值硬比对——所有可引用数字都在这里算成指标叶子
 * （{@code {"value": x, "unit": "y"}}），文本（公司名/行业/报告期号）只作背景，模型不得写进正文。
 *
 * <p><b>取数口径</b>（SPEC ②）：主营构成取 trade_date（含）之前最近两个<b>有披露</b>的报告期
 * 整块对比；改名史取全部记录（尾部 5 条进载荷）；画像取 stock_basic 单行。银行等不披露
 * 主营构成的标的输出 {@code mainbz.status="missing"}，由 prompt 降级结论——数据稀疏不是缺陷。
 */
@Component
public class BusinessOverviewFactAssembler {

    private static final DateTimeFormatter COMPACT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal YI_DIVISOR = BigDecimal.valueOf(100_000_000L);
    /** 上一期占比缺披露时说明口径（notes 用，不带数字）。 */
    private static final String NOTE_NO_PREV_PERIOD = "主营构成只有最近一期披露，无上期可比";

    private final StockBasicMapper stockBasicMapper;
    private final FinaMainbzMapper mainbzMapper;
    private final StockNamechangeMapper namechangeMapper;

    public BusinessOverviewFactAssembler(StockBasicMapper stockBasicMapper,
                                         FinaMainbzMapper mainbzMapper,
                                         StockNamechangeMapper namechangeMapper) {
        this.stockBasicMapper = stockBasicMapper;
        this.mainbzMapper = mainbzMapper;
        this.namechangeMapper = namechangeMapper;
    }

    /**
     * 装配单标的业务速览事实载荷。
     *
     * @param facts 单标的已 seal 事实视图（只取 ts_code/trade_date；维表走只读 Mapper）
     * @return 载荷（结构见 SPEC ③）
     */
    public Map<String, Object> assemble(FactBundle facts) {
        String tsCode = facts.tsCode();
        String tradeDate = facts.tradeDate();
        List<String> notes = new ArrayList<>();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stock_code", tsCode);
        payload.put("trade_date", tradeDate);
        payload.put("profile", profile(tsCode, tradeDate));
        payload.put("namechange", namechange(tsCode));
        payload.put("mainbz", mainbz(tsCode, tradeDate, notes));
        if (!notes.isEmpty()) {
            payload.put("notes", notes);
        }
        return payload;
    }

    /* ================================================================ 画像 */

    private Map<String, Object> profile(String tsCode, String tradeDate) {
        StockBasicEntity basic = stockBasicMapper.selectProfile(tsCode);
        if (basic == null) {
            // stock_basic 是全流水线的地基（S1 筛选用同一张表），池内标的无档案属编排缺陷
            throw ApiException.of(CapabilityErrorCode.FACT_INVALID,
                    "stock_basic 无该标的档案：" + tsCode);
        }
        Map<String, Object> profile = new LinkedHashMap<>();
        putIfPresent(profile, "name", basic.getName());
        putIfPresent(profile, "industry", basic.getIndustry());
        putIfPresent(profile, "area", basic.getArea());
        putIfPresent(profile, "market", basic.getMarket());
        Integer listYears = listYears(basic.getListDate(), tradeDate);
        if (listYears != null) {
            profile.put("list_years", metric(listYears, BusinessOverviewFactSchema.UNIT_YEARS));
        }
        return profile;
    }

    /** 整数上市年数（本地日差，不足一年不输出该指标）；档案缺上市日期返回 null。 */
    private Integer listYears(String listDate, String tradeDate) {
        if (listDate == null || listDate.isBlank()) {
            return null;
        }
        try {
            int years = Period.between(
                    LocalDate.parse(listDate, COMPACT),
                    LocalDate.parse(tradeDate, COMPACT)).getYears();
            return years >= 0 ? years : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /* ================================================================ 改名史 */

    private Map<String, Object> namechange(String tsCode) {
        List<StockNamechangeEntity> history = namechangeMapper.selectByCode(tsCode);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("rename_count", metric(history.size(), BusinessOverviewFactSchema.UNIT_COUNT));
        if (!history.isEmpty()) {
            // 只带最近 5 次且不含日期——日期是背景，模型写进正文会被数字扫描判失败
            List<Map<String, Object>> recent = new ArrayList<>();
            history.stream()
                    .skip(Math.max(0, history.size() - 5))
                    .forEach(row -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("name", row.getName());
                        recent.add(item);
                    });
            block.put("history", recent);
        }
        return block;
    }

    /* ================================================================ 主营构成 */

    private Map<String, Object> mainbz(String tsCode, String tradeDate, List<String> notes) {
        List<String> periods = mainbzMapper.selectRecentPeriods(tsCode, tradeDate, 2);
        if (periods.isEmpty()) {
            notes.add("无主营业务构成披露（部分行业不披露该接口）");
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("status", BusinessOverviewFactSchema.MAINBZ_STATUS_MISSING);
            return block;
        }
        Map<String, List<FinaMainbzEntity>> byPeriod = groupByPeriod(
                mainbzMapper.selectByPeriods(tsCode, periods));
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("status", BusinessOverviewFactSchema.MAINBZ_STATUS_OK);
        block.put("latest_period", periods.get(0));
        String latest = periods.get(0);
        String prev = periods.size() > 1 ? periods.get(1) : null;
        if (prev != null) {
            block.put("prev_period", prev);
        }

        List<FinaMainbzEntity> latestRows = byPeriod.getOrDefault(latest, List.of());
        BigDecimal latestTotal = sumSales(latestRows);
        if (latestTotal.signum() <= 0) {
            notes.add("最近一期主营收入合计非正，占比不可比");
            return block;
        }
        block.put("item_count_latest", metric(latestRows.size(), BusinessOverviewFactSchema.UNIT_ITEMS));
        block.put("total_sales_latest_yi", metric(yi(latestTotal), BusinessOverviewFactSchema.UNIT_YI_YUAN));
        block.put("top1_ratio_latest", metric(topRatio(latestRows, 1, latestTotal),
                BusinessOverviewFactSchema.UNIT_PCT));
        block.put("top3_ratio_latest", metric(topRatio(latestRows, 3, latestTotal),
                BusinessOverviewFactSchema.UNIT_PCT));
        block.put("top_items", topItems(latestRows, latestTotal));

        if (prev == null) {
            notes.add(NOTE_NO_PREV_PERIOD);
            return block;
        }
        List<FinaMainbzEntity> prevRows = byPeriod.getOrDefault(prev, List.of());
        BigDecimal prevTotal = sumSales(prevRows);
        if (prevTotal.signum() <= 0) {
            notes.add("上一期主营收入合计非正，占比不可比");
            return block;
        }
        block.put("total_sales_prev_yi", metric(yi(prevTotal), BusinessOverviewFactSchema.UNIT_YI_YUAN));
        block.put("top1_ratio_prev", metric(topRatio(prevRows, 1, prevTotal),
                BusinessOverviewFactSchema.UNIT_PCT));
        block.put("top3_ratio_prev", metric(topRatio(prevRows, 3, prevTotal),
                BusinessOverviewFactSchema.UNIT_PCT));
        return block;
    }

    private Map<String, List<FinaMainbzEntity>> groupByPeriod(List<FinaMainbzEntity> rows) {
        Map<String, List<FinaMainbzEntity>> grouped = new LinkedHashMap<>();
        for (FinaMainbzEntity row : rows) {
            grouped.computeIfAbsent(row.getEndDate(), key -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    private BigDecimal sumSales(List<FinaMainbzEntity> rows) {
        BigDecimal total = BigDecimal.ZERO;
        for (FinaMainbzEntity row : rows) {
            if (row.getBzSales() != null) {
                total = total.add(row.getBzSales());
            }
        }
        return total;
    }

    /** 前 N 大主营收入占比（pct，2 位小数）；仅统计 bz_sales 非空行，分母是全部非空行合计。 */
    private BigDecimal topRatio(List<FinaMainbzEntity> rows, int topN, BigDecimal total) {
        List<BigDecimal> sales = rows.stream()
                .map(FinaMainbzEntity::getBzSales)
                .filter(value -> value != null && value.signum() > 0)
                .sorted((a, b) -> b.compareTo(a))
                .toList();
        BigDecimal topSum = BigDecimal.ZERO;
        for (int i = 0; i < Math.min(topN, sales.size()); i++) {
            topSum = topSum.add(sales.get(i));
        }
        return ratioPct(topSum, total);
    }

    /** 收入降序前 5 条，标量键 top1~top5：项目名（原文）+ 收入（亿元）+ 占比（pct）。
     * 路径无方括号（正文溯源标记的词法约束），叶子均可被 facts_used 引用。 */
    private Map<String, Object> topItems(List<FinaMainbzEntity> rows, BigDecimal total) {
        List<FinaMainbzEntity> sorted = rows.stream()
                .filter(row -> row.getBzSales() != null && row.getBzSales().signum() > 0)
                .sorted((a, b) -> b.getBzSales().compareTo(a.getBzSales()))
                .limit(BusinessOverviewFactSchema.TOP_ITEMS_LIMIT)
                .toList();
        Map<String, Object> items = new LinkedHashMap<>();
        int rank = 1;
        for (FinaMainbzEntity row : sorted) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("item", row.getBzItem());
            item.put("sales_yi", metric(yi(row.getBzSales()), BusinessOverviewFactSchema.UNIT_YI_YUAN));
            item.put("ratio", metric(ratioPct(row.getBzSales(), total), BusinessOverviewFactSchema.UNIT_PCT));
            items.put("top" + rank, item);
            rank++;
        }
        return items;
    }

    /* ================================================================ 数值口径 */

    /** 元 → 亿元，2 位小数。 */
    private static BigDecimal yi(BigDecimal yuan) {
        return yuan.divide(YI_DIVISOR, 2, RoundingMode.HALF_UP);
    }

    /** 占比 = 部分 / 合计 × 100，2 位小数。 */
    private static BigDecimal ratioPct(BigDecimal part, BigDecimal total) {
        return part.multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP);
    }

    private static Map<String, Object> metric(Object value, String unit) {
        Map<String, Object> leaf = new LinkedHashMap<>();
        leaf.put("value", value);
        leaf.put("unit", unit);
        return leaf;
    }

    private static void putIfPresent(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }
}
