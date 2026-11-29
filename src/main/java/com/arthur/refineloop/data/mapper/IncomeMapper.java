package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.IncomeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code income} 的只读查询：{@code calc_growth_screen} 的盈利质量分母
 * （{@code income.n_income} 与 {@code cashflow.n_cashflow_act} 同报告期相除）。
 *
 * <p>固定过滤 {@code report_type='1'}（合并报表），与 {@link CashflowMapper} 同口径。
 * 只读，不用于写入。
 */
@Mapper
public interface IncomeMapper {

    /**
     * 某一页标的在报告期 {@code [startDate, endDate]} 内的合并报表净利润行。
     *
     * @return 按 (ts_code, end_date) 升序的行
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, n_income "
            + "FROM income "
            + "WHERE report_type = '1' "
            + "AND end_date &gt;= #{startDate} AND end_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date"
            + "</script>")
    List<IncomeEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                    @Param("startDate") String startDate,
                                    @Param("endDate") String endDate);
}
