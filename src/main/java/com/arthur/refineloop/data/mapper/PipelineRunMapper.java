package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.PipelineRunEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * pipeline_run 数据访问：编排运行的唯一读写口。
 *
 * <p>状态流转（RUNNING/SUCCESS/FAILED/RETRY_WAIT/INTERRUPTED）由 {@code PipelineRunStore}
 * 统一执行；本接口只提供查询与 MyBatis-Plus 通用更新。
 */
@Mapper
public interface PipelineRunMapper extends BaseMapper<PipelineRunEntity> {

    String COLUMNS = "id, run_id, pipeline_id, trade_date, trigger_type, status, retry_wait_until, "
            + "item_total, item_success, item_failed, started_at, finished_at, error_msg, pool_meta, created_at";

    @Select("SELECT " + COLUMNS + " FROM pipeline_run WHERE run_id = #{runId}")
    PipelineRunEntity selectByRunId(@Param("runId") String runId);

    /** 同一流水线的运行中记录（互斥依据：同 pipeline_id 至多一个 RUNNING）。 */
    @Select("SELECT " + COLUMNS + " FROM pipeline_run WHERE pipeline_id = #{pipelineId} AND status = 'RUNNING' LIMIT 1")
    PipelineRunEntity selectRunningByPipelineId(@Param("pipelineId") String pipelineId);

    /** 启动期恢复扫描：重启前仍处于 RUNNING / RETRY_WAIT 的运行。 */
    @Select("SELECT " + COLUMNS + " FROM pipeline_run WHERE status IN ('RUNNING', 'RETRY_WAIT') ORDER BY id")
    List<PipelineRunEntity> selectInterruptible();

    /** run_id 编号生成：同 (trade_date, pipeline_id) 的最新编号。 */
    @Select("SELECT run_id FROM pipeline_run WHERE run_id LIKE #{prefix} || '%' "
            + "ORDER BY run_id DESC LIMIT 1")
    String selectLatestRunId(@Param("prefix") String prefix);
}
