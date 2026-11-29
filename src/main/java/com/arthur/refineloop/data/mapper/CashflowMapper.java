package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.CashflowEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code cashflow} 的只读查询：{@code calc_growth_screen} 的盈利质量口径
 * （经营现金流净额 / 净利润 ≥ 0.5）。
 *
 * <p>固定过滤 {@code report_type='1'}（合并报表）——现金流量表按
 * {@code (ts_code, end_date, report_type)} 幂等，混入单季/调整表会重复计数。
 * 只读，不用于写入。
 */
@Mapper
public interface CashflowMapper {

    /**
     * 某一页标的在报告期 {@code [startDate, endDate]} 内的合并报表现金流量行。
     *
     * @return 按 (ts_code, end_date) 升序的行
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, n_cashflow_act "
            + "FROM cashflow "
            + "WHERE report_type = '1' "
            + "AND end_date &gt;= #{startDate} AND end_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date"
            + "</script>")
    List<CashflowEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                      @Param("startDate") String startDate,
                                      @Param("endDate") String endDate);
}
