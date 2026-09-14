/**
 * 领域事件：引擎执行过程中发出的状态变化通知，是引擎与推送层之间唯一的耦合点。
 *
 * <p>依赖方向：只依赖 {@code model}；不依赖任何上层包。
 * 引擎只负责发出事件对象，由 SSE 组件订阅后推送给前端——引擎因此完全不需要知道 SSE 的存在。
 *
 * <p>关键类（M2 起）：NodeStatusEvent（节点状态变化）、ExecutionStatusEvent（执行状态变化）。
 */
package com.workflow.engine.engine.event;
