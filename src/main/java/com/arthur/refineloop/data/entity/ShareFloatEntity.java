package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 限售股解禁投影（表 {@code share_float}）：{@code screen_financial_redflag} 的解禁口径。
 *
 * <p>{@code floatRatio} 为解禁占比（%，Tushare 原始口径）；同一标的未来 30 日可能有多条
 * （不同 holder_name），由单元逐页汇总。不用于写入。
 */
@Getter
@Setter
public class ShareFloatEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 解禁日期 {@code yyyyMMdd}。 */
    private String floatDate;

    /** 解禁占比（%）。 */
    private BigDecimal floatRatio;
}
