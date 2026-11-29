/**
 * 流水线触发队列与轮询消费。
 *
 * <p>允许依赖 common / config(属性) / data / runner（消费回调）；延迟重试（S0 不达标）
 * 通过写入未来 {@code execute_at} 的触发实现，不占执行线程睡眠。
 */
package com.arthur.refineloop.pipeline.trigger;
