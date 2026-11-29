/**
 * 流水线运行状态持久化与断点恢复。
 *
 * <p>允许依赖 common / data；运行状态机（状态枚举、计数器、恢复扫描）的唯一读写口是
 * {@code PipelineRunStore} / {@code PipelineRunItemStore}。
 */
package com.arthur.refineloop.pipeline.run;
