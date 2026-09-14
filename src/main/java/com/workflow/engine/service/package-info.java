/**
 * 业务层：用例编排接口，把「定义管理」与「执行引擎」两个上下文串起来。
 *
 * <p>依赖方向：可依赖 {@code engine}、{@code mapper}、{@code model}；不得依赖 {@code controller}。
 *
 * <p>关键类（M1 起）：WorkflowDefinitionService（定义 CRUD）、ExecutionService（执行启停与查询）。
 */
package com.workflow.engine.service;
