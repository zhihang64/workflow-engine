/**
 * 策略层：各类节点的执行器实现，通过 {@code NodeExecutor} 接口被引擎插件化调用。
 *
 * <p>依赖方向：可依赖 {@code infra}（调 LLM / HTTP）；不得依赖 {@code controller}、{@code service}。
 *
 * <p>关键类（M1 起）：NodeExecutor（SPI 接口）、StartExecutor、EndExecutor、
 * LlmExecutor、HttpExecutor、ConditionExecutor。新增节点类型只需实现接口 + 加注解，引擎零改动。
 */
package com.workflow.engine.executor;