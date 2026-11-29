package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.ExpressEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code express} 的只读查询：{@code calc_growth_screen} 的最新业绩快报口径。
 *
 * <p>「最新披露」= 按 {@code end_date} 降序的第一行（幂等键 ts_code+end_date）。
 * 只读，不用于写入。
 */
@Mapper
public interface ExpressMapper {

    /**
     * 某一页标的的全部业绩快报行（按 ts_code, end_date DESC）。
     */
    @Select("<script>"
            + "SELECT ts_code, ann_date, end_date, yoy_net_profit "
            + "FROM express "
            + "WHERE ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date DESC"
            + "</script>")
    List<ExpressEntity> selectByCodes(@Param("tsCodes") List<String> tsCodes);
}
