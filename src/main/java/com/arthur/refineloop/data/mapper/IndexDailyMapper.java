package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.IndexDailyEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code index_daily} 的只读查询：{@code calc_trend_strength} 的基准指数序列
 * （指数代码取 {@code JudgmentProperties.benchmarkIndexCode}，默认沪深 300）。
 *
 * <p>单只指数一年窗口约 250 行，一次读取属可接受量级。只读，不用于写入。
 */
@Mapper
public interface IndexDailyMapper {

    /**
     * 单只指数在 {@code [startDate, endDate]} 窗口内的收盘序列。
     *
     * @param tsCode    指数代码（单只，非集合）
     * @param startDate 窗口起（含）{@code yyyyMMdd}
     * @param endDate   窗口止（含）{@code yyyyMMdd}
     * @return 按 trade_date 升序的行
     */
    @Select("SELECT ts_code, trade_date, close FROM index_daily "
            + "WHERE ts_code = #{tsCode} "
            + "AND trade_date >= #{startDate} AND trade_date <= #{endDate} "
            + "ORDER BY trade_date")
    List<IndexDailyEntity> selectWindow(@Param("tsCode") String tsCode,
                                        @Param("startDate") String startDate,
                                        @Param("endDate") String endDate);
}
