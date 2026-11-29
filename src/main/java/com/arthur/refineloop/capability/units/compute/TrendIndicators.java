package com.arthur.refineloop.capability.units.compute;

import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.Num;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * ta4j 指标薄封装：把后复权收盘序列变成 {@code SMA(n)} 布尔判断。
 *
 * <p>为什么只封装这一个用法：ta4j 的 BarSeries/Num 抽象是「整套技术指标库」级别的通用设施，
 * 直接散用会让单元代码充满框架类型；这里收敛成「给定序列与周期，返回最后一根 K 线是否站上均线」，
 * ta4j 类型不泄漏出本类。指标实现仍以 ta4j 为准（架构 §1 登记的分析计算库）。
 *
 * <p>确定性：序列只由调用方传入的收盘价决定，bar 的时间戳仅满足 ta4j 的非空要求（统一取
 * 正午 UTC），不参与计算。
 */
final class TrendIndicators {

    private TrendIndicators() {
    }

    /**
     * 收盘价是否站上 n 日简单均线（基于序列最后一根 K 线）。
     *
     * @param adjCloses 后复权收盘序列（升序，非空且长度 ≥ period）
     * @param period    均线周期
     * @return true = 最后一根收盘价 &gt; SMA(period)
     */
    static boolean closesAboveSma(List<BigDecimal> adjCloses, int period) {
        BarSeries series = new BaseBarSeriesBuilder().withName("trend").build();
        for (int i = 0; i < adjCloses.size(); i++) {
            BigDecimal close = adjCloses.get(i);
            // ta4j 要求逐根给时间戳；这里按索引递增构造，只满足非空/递增要求，不参与计算
            series.addBar(series.barBuilder()
                    .timePeriod(java.time.Duration.ofDays(1))
                    .endTime(barTime(i).toInstant())
                    .openPrice(close).highPrice(close).lowPrice(close).closePrice(close)
                    .volume(0)
                    .build());
        }
        int end = series.getEndIndex();
        ClosePriceIndicator closePrice = new ClosePriceIndicator(series);
        SMAIndicator sma = new SMAIndicator(closePrice, period);
        Num last = closePrice.getValue(end);
        Num average = sma.getValue(end);
        return last.isGreaterThan(average);
    }

    private static ZonedDateTime barTime(int index) {
        LocalDate base = LocalDate.of(2000, 1, 1).plusDays(index);
        return LocalDateTime.of(base, java.time.LocalTime.NOON).atOffset(ZoneOffset.UTC).toZonedDateTime();
    }
}
