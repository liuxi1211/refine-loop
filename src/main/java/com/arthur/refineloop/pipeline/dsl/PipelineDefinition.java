package com.arthur.refineloop.pipeline.dsl;

import java.util.List;

/**
 * 流水线定义（纯数据结构）：阶段列表 + 依赖 + 池引用；解释权只属于 {@code PipelineRunner}。
 *
 * <p>M1 用 Java DSL 代码定义（{@link Pipeline} 建造器），阈值/权重等参数走配置；
 * 定义是方法版本的一部分，改编排 = 升方法版本（T16 强校验）。
 *
 * @param pipelineId    流水线 id（大写字母开头，≤8 位，与判断编号口径一致）
 * @param name          展示名
 * @param methodVersion 方法版本号（如 {@code M1-v1.0}；emitJudgment 存档时冻结进判断）
 * @param school        分析流派（如 {@code growth_trend}；同周期内不得混用冲突流派）
 * @param stages        阶段列表（按执行顺序）
 */
public record PipelineDefinition(String pipelineId,
                                 String name,
                                 String methodVersion,
                                 String school,
                                 List<StageDefinition> stages) {

    public PipelineDefinition {
        if (pipelineId == null || !pipelineId.matches("[A-Z][A-Z0-9-]{0,7}")) {
            throw new IllegalArgumentException(
                    "pipelineId 必须为大写字母开头、仅大写/数字/连字符、1~8 位：" + pipelineId);
        }
        if (methodVersion == null || methodVersion.isBlank()) {
            throw new IllegalArgumentException("methodVersion 不能为空（emitJudgment 存档需要冻结方法版本）");
        }
        if (school == null || school.isBlank()) {
            throw new IllegalArgumentException("school 不能为空（同周期不得混用分析流派）");
        }
        stages = stages == null ? List.of() : List.copyOf(stages);
    }

    /** 按阶段 id 查找；不存在返回 null。 */
    public StageDefinition stage(String stageId) {
        return stages.stream()
                .filter(stage -> stage.stageId().equals(stageId))
                .findFirst()
                .orElse(null);
    }
}
