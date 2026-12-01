package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

/**
 * 股票曾用名投影（表 {@code stock_namechange}）：{@code interpret_business_overview} 的
 * 改名历史口径（更名频繁度是「主业漂移」的定性线索之一）。
 *
 * <p>不用于写入。
 */
@Getter
@Setter
public class StockNamechangeEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 曾用名。 */
    private String name;

    /** 使用起始日 {@code yyyyMMdd}。 */
    private String startDate;

    /** 使用截止日 {@code yyyyMMdd}（可为空 = 沿用至今）。 */
    private String endDate;

    /** 更名原因。 */
    private String changeReason;
}
