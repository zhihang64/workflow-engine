/**
 * 领域层：工作流执行的核心，只关心"图"的结构与调度，不关心节点具体干什么。
 *
 * <p>依赖方向：可依赖 {@code executor}（通过接口）、{@code mapper}、{@code infra}；
 * 不得依赖 {@code controller}、{@code service}。
 *
 * <p>关键类（M1 起）：DagScheduler（拓扑分层调度）、ExecutionStateMachine（状态机）、
 * ExecutionContext（执行上下文）、ParallelOrchestrator（同层并行编排）。
 */
package com.workflow.engine.engine;