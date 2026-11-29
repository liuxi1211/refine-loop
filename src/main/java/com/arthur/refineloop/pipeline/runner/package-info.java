/**
 * 流水线执行引擎：{@code PipelineRunner} 是唯一解释器。
 *
 * <p>允许依赖 common / config(属性) / data / capability / judgment / pipeline(dsl/run/trigger)。
 * 所有流水线共享同一套阶段语义、池推导、失败语义与进度上报，禁止出现第二条执行路径。
 */
package com.arthur.refineloop.pipeline.runner;
