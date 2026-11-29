/**
 * 流水线域（T12）：P1 等分析流水线的 DSL 定义与唯一执行引擎。
 *
 * <p><b>职责</b>：{@code dsl} 纯数据结构 + 启动期校验；{@code runner} 唯一解释器
 * （阶段状态机、标的池推导、断点续跑）；{@code run}/{@code trigger} 运行状态持久化与触发轮询。
 *
 * <p><b>允许依赖</b>：common / config(属性) / data / capability / judgment。
 * 禁止依赖 web / ops / tushare / user（规范 01 §4 矩阵）。
 *
 * <p><b>不变量</b>：
 * <ul>
 *   <li>{@code PipelineRunner} 是唯一解释器——所有流水线共享同一套阶段语义、降级路径与进度上报；</li>
 *   <li>事实按 {@code run_id} 追加隔离，判断存档必须携带本次 {@code runId}（T12 前置契约）；</li>
 *   <li>只有 {@code screen_*} 单元可改变标的池成员，{@code calc_*} 单元只附加事实。</li>
 * </ul>
 */
package com.arthur.refineloop.pipeline;
