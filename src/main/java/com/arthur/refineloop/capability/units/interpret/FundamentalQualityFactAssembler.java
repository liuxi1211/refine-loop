package com.arthur.refineloop.capability.units.interpret;

import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.data.entity.BalancesheetEntity;
import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import com.arthur.refineloop.data.entity.ForecastEntity;
import com.arthur.refineloop.data.entity.IncomeEntity;
import com.arthur.refineloop.data.entity.CashflowEntity;
import com.arthur.refineloop.data.mapper.BalancesheetMapper;
import com.arthur.refineloop.data.mapper.CashflowMapper;
import com.arthur.refineloop.data.mapper.FinaIndicatorMapper;
import com.arthur.refineloop.data.mapper.ForecastMapper;
import com.arthur.refineloop.data.mapper.IncomeMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 财务质量解读单元的事实载荷装配器：五张财务表 → 增长质量三问的裁剪事实。
 *
 * <p><b>取数口径</b>（SPEC ②）：财务指标/利润表/现金流量表/资产负债表统一取
 * {@code [tradeDate − 3 自然年, tradeDate]} 的报告期窗口、合并报表（{@code report_type='1'}）；
 * 「最近两期」= 窗口尾部两行（各表独立取尾，报告期互不对齐时在 {@code periods} 里如实登记）。
 * 现金流覆盖比取利润表与现金流量表<b>同报告期</b>的交集（口径不一致的比值是编造）。
 *
 * <p><b>数据稀疏不是缺陷</b>：任何一块缺席就省略对应块并写 {@code notes}，由 prompt 降级结论。
 */
@Component
public class FundamentalQualityFactAssembler {

    private final FinaIndicatorMapper indicatorMapper;
    private final IncomeMapper incomeMapper;
    private final CashflowMapper cashflowMapper;
    private final BalancesheetMapper balancesheetMapper;
    private final ForecastMapper forecastMapper;

    public FundamentalQualityFactAssembler(FinaIndicatorMapper indicatorMapper,
                                           IncomeMapper incomeMapper,
                                           CashflowMapper cashflowMapper,
                                           BalancesheetMapper balancesheetMapper,
                                           ForecastMapper forecastMapper) {
        this.indicatorMapper = indicatorMapper;
        this.incomeMapper = incomeMapper;
        this.cashflowMapper = cashflowMapper;
        this.balancesheetMapper = balancesheetMapper;
        this.forecastMapper = forecastMapper;
    }

    /**
     * 装配单标的财务质量事实载荷。
     *
     * @param facts 单标的已 seal 事实视图（只取 ts_code/trade_date；财务数据走只读 Mapper）
     * @return 载荷（结构见 SPEC ③）
     */
    public Map<String, Object> assemble(FactBundle facts) {
        String tsCode = facts.tsCode();
        String tradeDate = facts.tradeDate();
        String startDate = LocalDate.parse(tradeDate, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"))
                .minusYears(FundamentalQualityFactSchema.WINDOW_YEARS)
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
        List<String> notes = new ArrayList<>();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stock_code", tsCode);
        payload.put("trade_date", tradeDate);
        Map<String, Object> periods = new LinkedHashMap<>();
        Map<String, Object> growth = growth(tsCode, startDate, tradeDate, periods, notes);
        if (!growth.isEmpty()) {
            payload.put("growth", growth);
        }
        Map<String, Object> quality = quality(tsCode, startDate, tradeDate, periods, notes);
        if (!quality.isEmpty()) {
            payload.put("quality", quality);
        }
        Map<String, Object> risk = risk(tsCode, startDate, tradeDate, periods, notes);
        if (!risk.isEmpty()) {
            payload.put("risk", risk);
        }
        Map<String, Object> forecast = forecast(tsCode, periods);
        if (!forecast.isEmpty()) {
            payload.put("forecast_hint", forecast);
        }
        if (!periods.isEmpty()) {
            payload.put("periods", periods);
        }
        if (!notes.isEmpty()) {
            payload.put("notes", notes);
        }
        return payload;
    }

    /* ================================================================ ① 可持续性：增长与加速度 */

    private Map<String, Object> growth(String tsCode, String startDate, String endDate,
                                       Map<String, Object> periods, List<String> notes) {
        List<FinaIndicatorEntity> rows = indicatorMapper.selectQualityWindow(tsCode, startDate, endDate);
        if (rows.size() < 2) {
            notes.add("财务指标不足两期，增长与加速度缺席");
            return latestRoe(rows, periods);
        }
        FinaIndicatorEntity latest = rows.get(rows.size() - 1);
        FinaIndicatorEntity prev = rows.get(rows.size() - 2);
        periods.put("indicator_latest", latest.getEndDate());
        periods.put("indicator_prev", prev.getEndDate());

        Map<String, Object> block = new LinkedHashMap<>();
        if (latest.getOrYoy() != null) {
            block.put("or_yoy_latest", pct(latest.getOrYoy()));
            if (prev.getOrYoy() != null) {
                block.put("or_yoy_prev", pct(prev.getOrYoy()));
                block.put("or_yoy_accel", pct(latest.getOrYoy().subtract(prev.getOrYoy())));
            }
        }
        if (latest.getDtNetprofitYoy() != null) {
            block.put("np_yoy_latest", pct(latest.getDtNetprofitYoy()));
            if (prev.getDtNetprofitYoy() != null) {
                block.put("np_yoy_prev", pct(prev.getDtNetprofitYoy()));
                block.put("np_yoy_accel", pct(latest.getDtNetprofitYoy().subtract(prev.getDtNetprofitYoy())));
            }
        }
        if (latest.getRoe() != null) {
            block.put("roe_latest", pct(latest.getRoe()));
        }
        return block;
    }

    private Map<String, Object> latestRoe(List<FinaIndicatorEntity> rows, Map<String, Object> periods) {
        Map<String, Object> block = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            FinaIndicatorEntity latest = rows.get(rows.size() - 1);
            periods.put("indicator_latest", latest.getEndDate());
            if (latest.getRoe() != null) {
                block.put("roe_latest", pct(latest.getRoe()));
            }
        }
        return block;
    }

    /* ================================================================ ② 真实性：现金流覆盖 + 毛利率 */

    private Map<String, Object> quality(String tsCode, String startDate, String endDate,
                                        Map<String, Object> periods, List<String> notes) {
        Map<String, BigDecimal> income = byPeriod(incomeMapper.selectWindow(List.of(tsCode), startDate, endDate),
                IncomeEntity::getEndDate, IncomeEntity::getNIncome);
        Map<String, BigDecimal> cashflow = byPeriod(cashflowMapper.selectWindow(List.of(tsCode), startDate, endDate),
                CashflowEntity::getEndDate, CashflowEntity::getNCashflowAct);
        Set<String> common = new HashSet<>(income.keySet());
        common.retainAll(cashflow.keySet());
        if (common.isEmpty()) {
            notes.add("利润表与现金流量表无同报告期交集，现金流覆盖比缺席");
            return grossMargins(tsCode, startDate, endDate, periods, notes);
        }
        List<String> sorted = common.stream().sorted().toList();

        Map<String, Object> block = grossMargins(tsCode, startDate, endDate, periods, notes);
        String latest = sorted.get(sorted.size() - 1);
        periods.putIfAbsent("quality_latest", latest);
        BigDecimal latestIncome = income.get(latest);
        if (latestIncome.signum() > 0) {
            block.put("ocf_np_latest", ratio(cashflow.get(latest).divide(latestIncome, 4, RoundingMode.HALF_UP)));
            if (sorted.size() > 1) {
                String prev = sorted.get(sorted.size() - 2);
                BigDecimal prevIncome = income.get(prev);
                if (prevIncome.signum() > 0) {
                    block.put("ocf_np_prev", ratio(cashflow.get(prev).divide(prevIncome, 4, RoundingMode.HALF_UP)));
                }
            }
        } else {
            notes.add("最近可比报告期净利润非正，现金流覆盖比不可比");
        }
        return block;
    }

    private Map<String, Object> grossMargins(String tsCode, String startDate, String endDate,
                                             Map<String, Object> periods, List<String> notes) {
        List<FinaIndicatorEntity> rows = indicatorMapper.selectQualityWindow(tsCode, startDate, endDate);
        Map<String, Object> block = new LinkedHashMap<>();
        if (rows.size() < 2) {
            notes.add("财务指标不足两期，毛利率趋势缺席");
            return block;
        }
        FinaIndicatorEntity latest = rows.get(rows.size() - 1);
        FinaIndicatorEntity prev = rows.get(rows.size() - 2);
        if (latest.getGrossprofitMargin() != null) {
            block.put("gross_margin_latest", pct(latest.getGrossprofitMargin()));
            if (prev.getGrossprofitMargin() != null) {
                block.put("gross_margin_prev", pct(prev.getGrossprofitMargin()));
            }
        }
        return block;
    }

    /* ================================================================ ③ 风险：杠杆、流动性、预告 */

    private Map<String, Object> risk(String tsCode, String startDate, String endDate,
                                     Map<String, Object> periods, List<String> notes) {
        List<FinaIndicatorEntity> rows = indicatorMapper.selectQualityWindow(tsCode, startDate, endDate);
        Map<String, Object> block = new LinkedHashMap<>();
        if (rows.size() >= 2) {
            FinaIndicatorEntity latest = rows.get(rows.size() - 1);
            FinaIndicatorEntity prev = rows.get(rows.size() - 2);
            if (latest.getDebtToAssets() != null) {
                block.put("debt_ratio_latest", pct(latest.getDebtToAssets()));
                if (prev.getDebtToAssets() != null) {
                    block.put("debt_ratio_prev", pct(prev.getDebtToAssets()));
                }
            }
        } else {
            notes.add("财务指标不足两期，资产负债率趋势缺席");
        }

        List<BalancesheetEntity> sheets = balancesheetMapper.selectWindow(tsCode, startDate, endDate);
        if (sheets.isEmpty()) {
            notes.add("无资产负债表披露，流动比率缺席");
            return block;
        }
        BalancesheetEntity latestSheet = sheets.get(sheets.size() - 1);
        periods.put("balancesheet_latest", latestSheet.getEndDate());
        if (latestSheet.getTotalCurLiab() != null && latestSheet.getTotalCurLiab().signum() > 0
                && latestSheet.getTotalCurAssets() != null) {
            block.put("current_ratio_latest", ratio(
                    latestSheet.getTotalCurAssets().divide(latestSheet.getTotalCurLiab(), 4, RoundingMode.HALF_UP)));
            if (sheets.size() > 1) {
                BalancesheetEntity prevSheet = sheets.get(sheets.size() - 2);
                if (prevSheet.getTotalCurLiab() != null && prevSheet.getTotalCurLiab().signum() > 0
                        && prevSheet.getTotalCurAssets() != null) {
                    block.put("current_ratio_prev", ratio(
                            prevSheet.getTotalCurAssets().divide(prevSheet.getTotalCurLiab(), 4, RoundingMode.HALF_UP)));
                }
            }
        }
        return block;
    }

    private Map<String, Object> forecast(String tsCode, Map<String, Object> periods) {
        List<ForecastEntity> rows = forecastMapper.selectByCodes(List.of(tsCode));
        if (rows.isEmpty()) {
            return Map.of();
        }
        ForecastEntity latest = rows.get(0);
        periods.put("forecast_end", latest.getEndDate());
        Map<String, Object> block = new LinkedHashMap<>();
        if (latest.getType() != null && !latest.getType().isBlank()) {
            block.put("type", latest.getType());
        }
        if (latest.getPChangeMin() != null) {
            block.put("change_min", pct(latest.getPChangeMin()));
        }
        if (latest.getPChangeMax() != null) {
            block.put("change_max", pct(latest.getPChangeMax()));
        }
        return block;
    }

    /* ================================================================ 数值口径 */

    private interface PeriodValue<E> {
        String period(E row);
    }

    private interface PeriodNumber<E> {
        BigDecimal value(E row);
    }

    private static <E> Map<String, BigDecimal> byPeriod(Iterable<E> rows, PeriodValue<E> period,
                                                        PeriodNumber<E> value) {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        for (E row : rows) {
            BigDecimal number = value.value(row);
            if (number != null) {
                map.put(period.period(row), number);
            }
        }
        return map;
    }

    private static Map<String, Object> pct(BigDecimal value) {
        return metric(value.setScale(2, RoundingMode.HALF_UP), FundamentalQualityFactSchema.UNIT_PCT);
    }

    private static Map<String, Object> ratio(BigDecimal value) {
        return metric(value.setScale(2, RoundingMode.HALF_UP), FundamentalQualityFactSchema.UNIT_RATIO);
    }

    private static Map<String, Object> metric(BigDecimal value, String unit) {
        Map<String, Object> leaf = new LinkedHashMap<>();
        leaf.put("value", value.doubleValue());
        leaf.put("unit", unit);
        return leaf;
    }
}
