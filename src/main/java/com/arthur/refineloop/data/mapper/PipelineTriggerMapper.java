package com.arthur.refineloop.data.mapper;

import com.arthur.refineloop.data.entity.PipelineTriggerEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * pipeline_trigger 数据访问：触发队列（每分钟轮询消费）。
 */
@Mapper
public interface PipelineTriggerMapper extends BaseMapper<PipelineTriggerEntity> {

    /** 到期待消费的触发（按入队顺序）。 */
    @Select("SELECT id, trigger_id, trigger_type, pipeline_id, payload, execute_at, status, consumed_at, created_at "
            + "FROM pipeline_trigger WHERE status = 'PENDING' AND execute_at <= #{now} "
            + "ORDER BY id LIMIT #{limit}")
    List<PipelineTriggerEntity> selectDue(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 认领一条到期触发：仅当仍为 PENDING 时置 CONSUMED（乐观更新）。
     *
     * @return 影响行数；0 表示已被其他消费方认领
     */
    @Update("UPDATE pipeline_trigger SET status = 'CONSUMED', consumed_at = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int claim(@Param("id") Long id, @Param("now") LocalDateTime now);
}
