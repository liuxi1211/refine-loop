package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.PipelineRunItemEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * pipeline_run_item 数据访问：标的 × 阶段执行明细，断点恢复的最小粒度。
 */
@Mapper
public interface PipelineRunItemMapper extends BaseMapper<PipelineRunItemEntity> {

    String COLUMNS = "id, run_id, ts_code, unit_id, stage, status, fact_summary, degraded, duration_ms, "
            + "error_msg, created_at";

    @Select("SELECT " + COLUMNS + " FROM pipeline_run_item WHERE run_id = #{runId} ORDER BY stage, ts_code, id")
    List<PipelineRunItemEntity> selectByRunId(@Param("runId") String runId);

    @Select("SELECT " + COLUMNS + " FROM pipeline_run_item WHERE run_id = #{runId} AND stage = #{stage} "
            + "ORDER BY ts_code, id")
    List<PipelineRunItemEntity> selectByRunAndStage(@Param("runId") String runId, @Param("stage") String stage);

    @Select("SELECT " + COLUMNS + " FROM pipeline_run_item WHERE run_id = #{runId} AND stage = #{stage} "
            + "AND ts_code = #{tsCode} LIMIT 1")
    PipelineRunItemEntity selectByRunAndStageAndTsCode(@Param("runId") String runId,
                                                       @Param("stage") String stage,
                                                       @Param("tsCode") String tsCode);
}
