package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 现金流量表投影（表 {@code cashflow}，{@code report_type='1'} 合并报表）：
 * {@code calc_growth_screen} 的盈利质量口径（经营现金流净额）。
 *
 * <p>金额为元。与 {@code income.n_income} 同报告期相除得 {@code ocf_np_ratio}。
 * 不用于写入。
 */
@Getter
@Setter
public class CashflowEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 经营活动产生的现金流量净额（元，累计口径）。 */
    private BigDecimal nCashflowAct;
}
