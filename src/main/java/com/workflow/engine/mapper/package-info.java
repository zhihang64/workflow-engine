/**
 * 数据访问层：MyBatis-Plus Mapper 接口，与数据库表一一对应，只做单表与简单条件查询。
 *
 * <p>依赖方向：可依赖 {@code model.entity}；不得依赖 {@code controller}、{@code engine}。
 * 复杂查询落 XML，不在这里写业务判断。
 *
 * <p>关键类（M1 起）：WorkflowDefinitionMapper、WorkflowNodeMapper、WorkflowEdgeMapper、
 * WorkflowExecutionMapper、NodeExecutionMapper。
 */
package com.workflow.engine.mapper;
