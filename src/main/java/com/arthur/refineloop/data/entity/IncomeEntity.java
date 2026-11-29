package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 利润表投影（表 {@code income}，{@code report_type='1'} 合并报表）：
 * {@code calc_growth_screen} 的盈利质量分母（净利润）。
 *
 * <p>金额为元。不用于写入。
 */
@Getter
@Setter
public class IncomeEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 净利润（含少数股东损益，元，累计口径）。 */
    private BigDecimal nIncome;
}
