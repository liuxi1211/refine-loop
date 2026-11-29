package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 股东户数投影（表 {@code stk_holdernumber}）：{@code screen_financial_redflag} 的
 * 户数激增口径（最近两期环比）。
 *
 * <p>{@code holderNum} 为户数（Tushare 原始口径为户，镜像列 DECIMAL）。不用于写入。
 */
@Getter
@Setter
public class StkHolderNumberEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 统计截止日 {@code yyyyMMdd}。 */
    private String endDate;

    /** 股东户数（户）。 */
    private BigDecimal holderNum;
}
