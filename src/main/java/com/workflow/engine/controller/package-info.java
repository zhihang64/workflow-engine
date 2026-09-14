/**
 * 协议层：对外 REST API 入口，只负责收请求、参数校验与响应封装，不写业务逻辑。
 *
 * <p>依赖方向：可依赖 {@code service}、{@code model}；不得被 {@code service}、{@code engine}、
 * {@code executor} 依赖。
 *
 * <p>关键类（M1 起）：WorkflowDefinitionController（定义 CRUD）、ExecutionController（触发 / 查询 / 取消）。
 */
package com.workflow.engine.controller;
