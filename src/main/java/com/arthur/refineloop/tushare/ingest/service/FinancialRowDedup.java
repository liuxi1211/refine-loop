package com.arthur.refineloop.tushare.ingest.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 财务表行级去重（纯函数）：同一 (ts_code, end_date, report_type) 只保留最新 ann_date 的行。
 *
 * <p>income/balancesheet/cashflow 的更正公告以更新的 ann_date 重复出现，不去重会靠
 * upsert 幂等键冲突反复覆盖，且旧 ann_date 行会与新行共存污染读侧。
 */
public final class FinancialRowDedup {

    private FinancialRowDedup() {
    }

    public static List<Map<String, Object>> keepLatestAnnDate(List<Map<String, Object>> rows) {
        Map<String, Map<String, Object>> latest = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String key = row.get("ts_code") + "|" + row.get("end_date") + "|" + row.get("report_type");
            Map<String, Object> existing = latest.get(key);
            if (existing == null || compareAnnDate(row.get("ann_date"), existing.get("ann_date")) > 0) {
                latest.put(key, row);
            }
        }
        return new ArrayList<>(latest.values());
    }

    private static int compareAnnDate(Object a, Object b) {
        return String.valueOf(a).compareTo(String.valueOf(b));
    }
}
