package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 主营业务构成投影（表 {@code fina_mainbz}）：{@code interpret_business_overview} 的
 * 收入结构口径（最近与上一报告期的主营构成，占比由消费方按 {@code bz_sales / Σbz_sales} 现算）。
 *
 * <p>单位口径：金额 = 元（镜像表原始口径，消费方负责换算亿元）。注意本表<b>没有</b>占比列
 * （Tushare 该接口不返回 percent），任何占比都必须由代码计算，禁止让模型自算（数字纪律）。
 * 不用于写入。
 */
@Getter
@Setter
public class FinaMainbzEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 报告期 {@code yyyyMMdd}。 */
    private String endDate;

    /** 主营项目名称。 */
    private String bzItem;

    /** 主营项目编码。 */
    private String bzCode;

    /** 主营收入（元）。 */
    private BigDecimal bzSales;

    /** 主营利润（元）。 */
    private BigDecimal bzProfit;

    /** 主营成本（元）。 */
    private BigDecimal bzCost;
}
