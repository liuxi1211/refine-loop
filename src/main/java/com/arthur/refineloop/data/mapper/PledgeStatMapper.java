package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.PledgeStatEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code pledge_stat} 的只读查询：{@code screen_financial_redflag} 的质押比例口径。
 *
 * <p>「最新一期质押统计」= 按 {@code end_date} 降序的第一行（同 {@link FinaAuditMapper}
 * 的取数理由：不做窗口函数，降序全量 + 调用方取首行）。只读，不用于写入。
 */
@Mapper
public interface PledgeStatMapper {

    /**
     * 某一页标的在报告期 {@code [startDate, endDate]} 内的质押统计行（按 ts_code, end_date DESC）。
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, pledge_ratio "
            + "FROM pledge_stat "
            + "WHERE end_date &gt;= #{startDate} AND end_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date DESC"
            + "</script>")
    List<PledgeStatEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                        @Param("startDate") String startDate,
                                        @Param("endDate") String endDate);

    /**
     * 覆盖率查询：报告期在 {@code sinceDate}（含）之后有质押统计的代码集合。
     */
    @Select("<script>"
            + "SELECT DISTINCT ts_code FROM pledge_stat "
            + "WHERE end_date &gt;= #{sinceDate} AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach>"
            + "</script>")
    List<String> selectCodesWithData(@Param("tsCodes") List<String> tsCodes,
                                     @Param("sinceDate") String sinceDate);
}
