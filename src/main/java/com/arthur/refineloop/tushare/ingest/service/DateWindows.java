package com.arthur.refineloop.tushare.ingest.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 接入拉取的日期窗口切片工具（纯函数）：月/年/季末/周五/自定义天数切片。
 *
 * <p>切片的存在理由是 Tushare offset≤100000 上限（50101）：任何单次查询的区间按行数估算
 * 超限前先切成小窗口（教训见 share_float 2023-11 解禁暴涨案例）。
 */
public final class DateWindows {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    /** 月窗口月数上限（60 年，防御性避免解析异常区间导致死循环）。 */
    private static final int MAX_MONTHS = 720;

    /** yyyyMMdd 格式器（表级行为类解析业务日期复用）。 */
    public static DateTimeFormatter fmt() {
        return FMT;
    }

    private DateWindows() {
    }

    /** [start,end] 按自然月枚举（首尾月按区间自然落在边界内）。 */
    public static List<YearMonth> monthsBetween(String start, String end) {
        LocalDate startDate = LocalDate.parse(start, FMT);
        LocalDate endDate = LocalDate.parse(end, FMT);
        List<YearMonth> months = new ArrayList<>();
        YearMonth cursor = YearMonth.from(startDate);
        YearMonth last = YearMonth.from(endDate);
        while (!cursor.isAfter(last) && months.size() < MAX_MONTHS) {
            months.add(cursor);
            cursor = cursor.plusMonths(1);
        }
        return months;
    }

    /** 把一个月切成 ≤sliceDays 天的 [起,止] 小片（如 1-8 / 9-16 / 17-24 / 25-月末）。 */
    public static List<LocalDate[]> monthSlices(YearMonth month, int sliceDays) {
        List<LocalDate[]> slices = new ArrayList<>(4);
        for (int begin = 1; begin <= month.lengthOfMonth(); begin += sliceDays) {
            int end = Math.min(begin + sliceDays - 1, month.lengthOfMonth());
            slices.add(new LocalDate[]{month.atDay(begin), month.atDay(end)});
        }
        return slices;
    }

    /** 把 [start,end] 按自然年切成年窗口（首尾年按区间边界裁剪）。 */
    public static List<LocalDate[]> yearSlices(String start, String end) {
        LocalDate s = LocalDate.parse(start, FMT);
        LocalDate e = LocalDate.parse(end, FMT);
        List<LocalDate[]> windows = new ArrayList<>();
        for (int year = s.getYear(); year <= e.getYear(); year++) {
            LocalDate windowStart = (year == s.getYear()) ? s : LocalDate.of(year, 1, 1);
            LocalDate windowEnd = (year == e.getYear()) ? e : LocalDate.of(year, 12, 31);
            windows.add(new LocalDate[]{windowStart, windowEnd});
        }
        return windows;
    }

    /** [start,end] 内的季度末日期（yyyyMMdd 字符串，升序）。 */
    public static List<String> quarterEnds(String start, String end) {
        LocalDate startDate = LocalDate.parse(start, FMT);
        LocalDate endDate = LocalDate.parse(end, FMT);
        List<String> result = new ArrayList<>();
        int year = startDate.getYear();
        while (year <= endDate.getYear()) {
            for (String mmdd : List.of("0331", "0630", "0930", "1231")) {
                LocalDate q = LocalDate.parse(year + mmdd, FMT);
                if (!q.isBefore(startDate) && !q.isAfter(endDate)) {
                    result.add(q.format(FMT));
                }
            }
            year++;
        }
        return result;
    }

    /** [start,end] 内的周五（yyyyMMdd 字符串，升序）。 */
    public static List<String> fridays(String start, String end) {
        LocalDate date = LocalDate.parse(start, FMT);
        LocalDate endDate = LocalDate.parse(end, FMT);
        while (date.getDayOfWeek().getValue() != 5) {
            date = date.plusDays(1);
        }
        List<String> result = new ArrayList<>();
        while (!date.isAfter(endDate)) {
            result.add(date.format(FMT));
            date = date.plusWeeks(1);
        }
        return result;
    }

    /** 两个 yyyyMMdd 字符串取较大者（null/空白视为最小）。 */
    public static String maxDate(String a, String b) {
        if (a == null || a.isBlank()) {
            return b;
        }
        return a.compareTo(b) >= 0 ? a : b;
    }

    /** LocalDate → yyyyMMdd。 */
    public static String format(LocalDate date) {
        return date.format(FMT);
    }
}
