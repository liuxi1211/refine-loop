package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.ForecastEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code forecast} 的只读查询：{@code calc_growth_screen} 的最新业绩预告口径。
 *
 * <p>「最新披露」= 按 {@code (end_date, ann_date)} 降序的第一行（同 {@link FinaAuditMapper}
 * 的取数理由：降序全量 + 调用方取首行）。只读，不用于写入。
 */
@Mapper
public interface ForecastMapper {

    /**
     * 某一页标的的全部业绩预告行（按 ts_code, end_date DESC, ann_date DESC）。
     */
    @Select("<script>"
            + "SELECT ts_code, ann_date, end_date, type, p_change_min, p_change_max "
            + "FROM forecast "
            + "WHERE ts_code IN "
            + "<foreach item='code' collection='tsCodes' open='(' separator=',' close=')'>#{code}</foreach> "
            + "ORDER BY ts_code, end_date DESC, ann_date DESC"
            + "</script>")
    List<ForecastEntity> selectByCodes(@Param("tsCodes") List<String> tsCodes);
}
