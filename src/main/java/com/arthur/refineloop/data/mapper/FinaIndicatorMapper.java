package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.FinaIndicatorEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code fina_indicator} 的只读查询：{@code calc_growth_screen}（最近 8 个报告期）与
 * {@code screen_financial_redflag}（最近 2 期扣非同比）的增长/亏损口径。
 *
 * <p>结果按 {@code (ts_code, end_date)} <b>升序</b>返回——增长加速度需要「本期 − 上期」的
 * 顺序语义，「最近 N 期」由调用方取列表尾部，不在 SQL 里做 LIMIT 子查询（SQLite 兼容 + 可审阅）。
 * 只读，不用于写入。
 */
@Mapper
public interface FinaIndicatorMapper {

    /**
     * 某一页标的在报告期 {@code [startDate, endDate]} 内的全部财务指标行。
     *
     * @param tsCodes   页内股票代码（非空，建议 ≤50 个）
     * @param startDate 报告期起（含）{@code yyyyMMdd}
     * @param endDate   报告期止（含）{@code yyyyMMdd}
     * @return 按 (ts_code, end_date) 升序的行
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, roe, or_yoy, dt_netprofit_yoy "
            + "FROM fina_indicator "
            + "WHERE end_date &gt;= #{startDate} AND end_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date"
            + "</script>")
    List<FinaIndicatorEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                           @Param("startDate") String startDate,
                                           @Param("endDate") String endDate);

    /**
     * 单标的在报告期 {@code [startDate, endDate]} 内的增长质量口径行（含毛利率与资产负债率）。
     *
     * <p>服务于 {@code interpret_fundamental_quality}（单标的解读，与批量版 {@link #selectWindow}
     * 分开：本方法额外取 {@code grossprofit_margin / debt_to_assets}，批量调用方不需要这两列，
     * 独立成方法避免把宽查询带进 S1 的每页 50 标的热路径）。
     *
     * @return 按 end_date 升序的行
     */
    @Select("SELECT ts_code, end_date, roe, or_yoy, dt_netprofit_yoy, grossprofit_margin, debt_to_assets "
            + "FROM fina_indicator "
            + "WHERE ts_code = #{tsCode} "
            + "AND end_date >= #{startDate} AND end_date <= #{endDate} "
            + "ORDER BY end_date")
    List<FinaIndicatorEntity> selectQualityWindow(@Param("tsCode") String tsCode,
                                                  @Param("startDate") String startDate,
                                                  @Param("endDate") String endDate);
}
