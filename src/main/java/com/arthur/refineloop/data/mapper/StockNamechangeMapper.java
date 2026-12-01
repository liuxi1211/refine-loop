package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.StockNamechangeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code stock_namechange} 的只读查询：{@code interpret_business_overview} 的改名历史口径。
 *
 * <p>升序返回（最早在前），「最近一次更名时间」由调用方取列表尾部。只读，不用于写入。
 */
@Mapper
public interface StockNamechangeMapper {

    /**
     * 某标的的全部曾用名记录。
     *
     * @return 按 start_date 升序的行；无更名记录返回空表
     */
    @Select("SELECT ts_code, name, start_date, end_date, change_reason "
            + "FROM stock_namechange WHERE ts_code = #{tsCode} ORDER BY start_date")
    List<StockNamechangeEntity> selectByCode(@Param("tsCode") String tsCode);
}
