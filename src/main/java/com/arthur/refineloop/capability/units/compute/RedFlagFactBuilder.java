package com.arthur.refineloop.capability.units.compute;

import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.config.ScreeningProperties;
import com.arthur.refineloop.data.entity.FinaAuditEntity;
import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import com.arthur.refineloop.data.entity.PledgeStatEntity;
import com.arthur.refineloop.data.entity.ShareFloatEntity;
import com.arthur.refineloop.data.entity.StkHolderNumberEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 财务红旗事实表组装：五类红旗 + 逐源覆盖状态 + 部分覆盖降级语义。
 *
 * <p><b>语义</b>（详案 7.3）：任一红旗 → {@code passed=false}；某数据源对该标的无有效数据
 * → 该项「未检」，notes 留痕、coverage 如实标注，<b>判定只基于已检项</b>——缺数据不是红旗
 * （缺数据判定属于 S0 数据门），把缺数伪装成红旗或伪装成无红旗都是错误。
 *
 * <p><b>notes 里不写数字</b>：红旗的阈值比较结果不进 notes，只有类型 + 数据日期 + 说明。
 */
public final class RedFlagFactBuilder {

    private static final int RATIO_SCALE = 4;

    private RedFlagFactBuilder() {
    }

    /**
     * 单只标的的计算输入（各数据源已由单元按页取好；行按时间降序）。
     *
     * @param pledgeRows   质押统计行（end_date 降序，窗口内）
     * @param floatRows    展望窗口内的解禁行（float_date 升序）
     * @param auditRow     最新审计意见行（全量降序首行）；无行为 null
     * @param indicatorRows 财务指标行（end_date 升序，最近 N 期）
     * @param holderRows   股东户数行（end_date 降序，窗口内）
     * @param auditCovered 该标的是否有窗口内的审计记录（覆盖率）
     * @param floatCovered 该标的是否有近窗口的解禁记录（覆盖率）
     */
    public record RedFlagInput(String tsCode,
                               String tradeDate,
                               ScreeningProperties properties,
                               List<PledgeStatEntity> pledgeRows,
                               List<ShareFloatEntity> floatRows,
                               FinaAuditEntity auditRow,
                               boolean auditCovered,
                               List<FinaIndicatorEntity> indicatorRows,
                               List<StkHolderNumberEntity> holderRows,
                               boolean floatCovered) {

        public RedFlagInput {
            pledgeRows = pledgeRows == null ? List.of() : List.copyOf(pledgeRows);
            floatRows = floatRows == null ? List.of() : List.copyOf(floatRows);
            indicatorRows = indicatorRows == null ? List.of() : List.copyOf(indicatorRows);
            holderRows = holderRows == null ? List.of() : List.copyOf(holderRows);
        }
    }

    /** 组装单只标的的红旗事实。 */
    public static FactResult build(RedFlagInput input) {
        ScreeningProperties props = input.properties();
        List<String> notes = new ArrayList<>(4);
        List<Map<String, Object>> flags = new ArrayList<>(2);
        Map<String, Object> coverage = new LinkedHashMap<>();

        checkPledge(input, props, flags, coverage, notes);
        checkShareFloat(input, props, flags, coverage, notes);
        checkAudit(input, props, flags, coverage, notes);
        checkDecline(input, flags, coverage, notes);
        checkHolderGrowth(input, props, flags, coverage, notes);

        boolean passed = flags.isEmpty();
        long uncovered = coverage.values().stream().filter(RedFlagFactSchema.COVERED_MISSING::equals).count();
        FactDataStatus status = uncovered == 0 ? FactDataStatus.COMPLETE
                : uncovered >= coverage.size() ? FactDataStatus.MISSING : FactDataStatus.DEGRADED;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts_code", input.tsCode());
        payload.put("trade_date", input.tradeDate());
        payload.put("data_status", statusText(status));
        payload.put(RedFlagFactSchema.PASSED, passed);
        payload.put(RedFlagFactSchema.RED_FLAGS, List.copyOf(flags));
        payload.put(RedFlagFactSchema.COVERAGE, coverage);
        payload.put("notes", List.copyOf(notes));
        return new FactResult(input.tsCode(), RedFlagFactSchema.UNIT_ID, RedFlagFactSchema.VERSION,
                RedFlagFactSchema.SCHEMA_VERSION, status, payload, notes);
    }

    // ================================================================ 五类检查

    private static void checkPledge(RedFlagInput input, ScreeningProperties props,
                                    List<Map<String, Object>> flags, Map<String, Object> coverage,
                                    List<String> notes) {
        PledgeStatEntity latest = input.pledgeRows().isEmpty() ? null : input.pledgeRows().get(0);
        if (latest == null || latest.getPledgeRatio() == null) {
            coverage.put("pledge", RedFlagFactSchema.COVERED_MISSING);
            notes.add("无有效质押统计数据，质押检查按未检处理");
            return;
        }
        coverage.put("pledge", RedFlagFactSchema.COVERED_CHECKED);
        if (latest.getPledgeRatio().compareTo(BigDecimal.valueOf(props.getPledgeMaxRatio())) > 0) {
            flags.add(flag(RedFlagFactSchema.FLAG_PLEDGE_HIGH, latest.getEndDate(),
                    "质押比例超过阈值"));
        }
    }

    private static void checkShareFloat(RedFlagInput input, ScreeningProperties props,
                                        List<Map<String, Object>> flags, Map<String, Object> coverage,
                                        List<String> notes) {
        if (!input.floatCovered()) {
            coverage.put("share_float", RedFlagFactSchema.COVERED_MISSING);
            notes.add("解禁数据源无近期记录，解禁检查按未检处理");
            return;
        }
        coverage.put("share_float", RedFlagFactSchema.COVERED_CHECKED);
        if (input.floatRows().isEmpty()) {
            return;
        }
        BigDecimal sum = BigDecimal.ZERO;
        String lastDate = null;
        for (ShareFloatEntity row : input.floatRows()) {
            if (row.getFloatRatio() != null) {
                sum = sum.add(row.getFloatRatio());
                lastDate = row.getFloatDate();
            }
        }
        if (sum.compareTo(BigDecimal.valueOf(props.getFloatMaxRatio())) > 0) {
            flags.add(flag(RedFlagFactSchema.FLAG_SHARE_FLOAT_NEAR, lastDate, "近期解禁占比超过阈值"));
        }
    }

    private static void checkAudit(RedFlagInput input, ScreeningProperties props,
                                   List<Map<String, Object>> flags, Map<String, Object> coverage,
                                   List<String> notes) {
        if (!input.auditCovered() || input.auditRow() == null) {
            coverage.put("audit", RedFlagFactSchema.COVERED_MISSING);
            notes.add("无窗口内审计记录，审计检查按未检处理");
            return;
        }
        String result = input.auditRow().getAuditResult();
        if (result == null || result.isBlank()) {
            coverage.put("audit", RedFlagFactSchema.COVERED_MISSING);
            notes.add("审计意见字段为空，审计检查按未检处理");
            return;
        }
        coverage.put("audit", RedFlagFactSchema.COVERED_CHECKED);
        boolean standard = props.getAuditOkTypes().stream().anyMatch(result::contains);
        if (!standard) {
            flags.add(flag(RedFlagFactSchema.FLAG_AUDIT_NON_STANDARD, input.auditRow().getEndDate(),
                    "审计意见不在白名单"));
        }
    }

    /** 扣非净利连续为负增长（镜像列无扣非绝对值，用同比代理，见 SPEC 偏差记录）。 */
    private static void checkDecline(RedFlagInput input, List<Map<String, Object>> flags,
                                     Map<String, Object> coverage, List<String> notes) {
        int need = input.properties().getLossStreakPeriods();
        List<BigDecimal> recent = new ArrayList<>(need);
        // indicatorRows 升序：从尾部取最近 N 期的扣非同比
        for (int i = input.indicatorRows().size() - 1; i >= 0 && recent.size() < need; i--) {
            BigDecimal yoy = input.indicatorRows().get(i).getDtNetprofitYoy();
            if (yoy != null) {
                recent.add(yoy);
            }
        }
        if (recent.size() < need) {
            coverage.put("fina_indicator", RedFlagFactSchema.COVERED_MISSING);
            notes.add("报告期不足，连续亏损检查按未检处理");
            return;
        }
        coverage.put("fina_indicator", RedFlagFactSchema.COVERED_CHECKED);
        boolean allNegative = recent.stream().allMatch(v -> v.signum() < 0);
        if (allNegative) {
            String dataDate = input.indicatorRows()
                    .get(input.indicatorRows().size() - 1).getEndDate();
            flags.add(flag(RedFlagFactSchema.FLAG_CONSECUTIVE_DECLINE, dataDate, "扣非净利同比连续为负"));
        }
    }

    private static void checkHolderGrowth(RedFlagInput input, ScreeningProperties props,
                                          List<Map<String, Object>> flags, Map<String, Object> coverage,
                                          List<String> notes) {
        List<StkHolderNumberEntity> rows = input.holderRows();
        if (rows.size() < 2 || rows.get(0).getHolderNum() == null || rows.get(1).getHolderNum() == null) {
            coverage.put("holder_number", RedFlagFactSchema.COVERED_MISSING);
            notes.add("股东户数期数不足，户数激增检查按未检处理");
            return;
        }
        BigDecimal previous = rows.get(1).getHolderNum();
        if (previous.signum() <= 0) {
            coverage.put("holder_number", RedFlagFactSchema.COVERED_MISSING);
            notes.add("上期股东户数无效，户数激增检查按未检处理");
            return;
        }
        coverage.put("holder_number", RedFlagFactSchema.COVERED_CHECKED);
        BigDecimal growthPct = rows.get(0).getHolderNum().subtract(previous)
                .divide(previous, RATIO_SCALE + 2, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100));
        if (growthPct.compareTo(BigDecimal.valueOf(props.getHolderNumGrowthMaxPct())) > 0) {
            flags.add(flag(RedFlagFactSchema.FLAG_HOLDER_NUM_SURGE, rows.get(0).getEndDate(),
                    "股东户数环比增幅超过阈值"));
        }
    }

    // ================================================================ 工具

    private static Map<String, Object> flag(String type, String dataDate, String detail) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("data_date", dataDate);
        item.put("detail", detail);
        return item;
    }

    private static String statusText(FactDataStatus status) {
        return switch (status) {
            case COMPLETE -> RedFlagFactSchema.STATUS_OK;
            case DEGRADED -> RedFlagFactSchema.STATUS_DEGRADED;
            case MISSING -> RedFlagFactSchema.STATUS_MISSING;
        };
    }
}
