/**
 * 流水线 DSL：纯数据结构与启动期校验，不含任何执行逻辑。
 *
 * <p>允许依赖 capability.spi（单元元数据）与 capability.runtime（UnitRegistry 查找）；
 * 执行语义一律在 {@code pipeline.runner}。
 */
package com.arthur.refineloop.pipeline.dsl;
