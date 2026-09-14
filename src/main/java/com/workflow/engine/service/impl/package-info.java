/**
 * 业务层实现：{@code service} 接口的具体实现，事务边界与依赖注入都落在这里。
 *
 * <p>依赖方向：可依赖 {@code service}、{@code engine}、{@code mapper}、{@code infra}；
 * 不得依赖 {@code controller}。
 *
 * <p>关键类（M1 起）：WorkflowDefinitionServiceImpl、ExecutionServiceImpl。
 */
package com.workflow.engine.service.impl;
