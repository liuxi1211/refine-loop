package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.ReportEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * report 数据访问：T12 仅写流水线判断的占位元数据行，真实报告归档属 T18。
 */
@Mapper
public interface ReportMapper extends BaseMapper<ReportEntity> {

    @Select("SELECT id, report_no, run_id, ts_code, trade_date, report_type, title, file_path, status, created_at "
            + "FROM report WHERE report_no = #{reportNo} LIMIT 1")
    ReportEntity selectByReportNo(@Param("reportNo") String reportNo);
}
