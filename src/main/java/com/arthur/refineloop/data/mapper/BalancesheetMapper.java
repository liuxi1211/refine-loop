package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.BalancesheetEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code balancesheet} 的只读查询：{@code interpret_fundamental_quality} 的流动性口径
 * （流动比率 = 流动资产 / 流动负债，最近与上一报告期）。
 *
 * <p>固定过滤 {@code report_type='1'}（合并报表），与 {@link IncomeMapper} 同口径。
 * 结果按 {@code (ts_code, end_date)} 升序，「最近 N 期」由调用方取列表尾部（与
 * {@link FinaIndicatorMapper} 相同的理由：升序全量 + 调用方取尾部，SQLite 兼容且可审阅）。
 * 只读，不用于写入。
 */
@Mapper
public interface BalancesheetMapper {

    /**
     * 某标的在报告期 {@code [startDate, endDate]} 内的合并报表流动资产/流动负债行。
     *
     * @return 按 (ts_code, end_date) 升序的行
     */
    @Select("SELECT ts_code, end_date, total_cur_assets, total_cur_liab "
            + "FROM balancesheet "
            + "WHERE report_type = '1' AND ts_code = #{tsCode} "
            + "AND end_date >= #{startDate} AND end_date <= #{endDate} "
            + "ORDER BY ts_code, end_date")
    List<BalancesheetEntity> selectWindow(@Param("tsCode") String tsCode,
                                          @Param("startDate") String startDate,
                                          @Param("endDate") String endDate);
}
