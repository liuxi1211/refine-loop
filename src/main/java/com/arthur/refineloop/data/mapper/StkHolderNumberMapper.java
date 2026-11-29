package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.StkHolderNumberEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code stk_holdernumber} 的只读查询：{@code screen_financial_redflag} 的
 * 股东户数激增口径（最近两期环比）。
 *
 * <p>「最近两期」= 按 {@code end_date} 降序的前两行（调用方分组截取）。
 * 只读，不用于写入。
 */
@Mapper
public interface StkHolderNumberMapper {

    /**
     * 某一页标的在统计截止日 {@code [startDate, endDate]} 内的户数行（按 ts_code, end_date DESC）。
     */
    @Select("<script>"
            + "SELECT ts_code, end_date, holder_num "
            + "FROM stk_holdernumber "
            + "WHERE end_date &gt;= #{startDate} AND end_date &lt;= #{endDate} "
            + "AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date DESC"
            + "</script>")
    List<StkHolderNumberEntity> selectWindow(@Param("tsCodes") List<String> tsCodes,
                                             @Param("startDate") String startDate,
                                             @Param("endDate") String endDate);

    /**
     * 覆盖率查询：统计截止日在 {@code sinceDate}（含）之后有户数记录的代码集合。
     */
    @Select("<script>"
            + "SELECT DISTINCT ts_code FROM stk_holdernumber "
            + "WHERE end_date &gt;= #{sinceDate} AND ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach>"
            + "</script>")
    List<String> selectCodesWithData(@Param("tsCodes") List<String> tsCodes,
                                     @Param("sinceDate") String sinceDate);
}
