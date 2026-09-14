/**
 * 配置层：Spring 装配与全局横切配置，只做"接线"，不承载业务逻辑。
 *
 * <p>依赖方向：可依赖 {@code mapper}、{@code infra}；不得依赖 {@code controller}、
 * {@code service}、{@code engine}。反过来，上层会读取本包的配置绑定类（如 {@code EngineProperties}）。
 *
 * <p>关键类（M1 / M2 起）：EngineProperties（引擎参数绑定）、EngineThreadPoolConfig（并行编排线程池）、
 * MybatisPlusConfig、GlobalExceptionHandler、OpenApiConfig。
 */
package com.workflow.engine.config;
