package com.arthur.refineloop.data.entity;

import lombok.Getter;
import lombok.Setter;

/**
 * 股票基础信息投影（表 {@code stock_basic}）：{@code screen_universe_baseline} 的
 * ST 识别（name）与上市天数（list_date）口径。
 *
 * <p>不用于写入。
 */
@Getter
@Setter
public class StockBasicEntity {

    /** 股票代码。 */
    private String tsCode;

    /** 股票简称（ST/*ST/退市整理以名称匹配）。 */
    private String name;

    /** 上市状态：L 上市 / D 退市 / P 暂停上市。 */
    private String listStatus;

    /** 上市日期 {@code yyyyMMdd}。 */
    private String listDate;

    /** 地域——{@code interpret_business_overview} 的画像口径，其余调用方不映射（恒为 null）。 */
    private String area;

    /** 所属行业（Tushare 申万口径）——{@code interpret_business_overview} 的画像口径，其余调用方不映射（恒为 null）。 */
    private String industry;

    /** 市场（主板/创业板等）——{@code interpret_business_overview} 的画像口径，其余调用方不映射（恒为 null）。 */
    private String market;
}
