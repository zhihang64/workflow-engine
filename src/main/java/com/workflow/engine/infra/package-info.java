/**
 * 基础设施适配层：把外部依赖（大模型、HTTP 接口、SSE 连接）封装成上层可用的抽象。
 *
 * <p>依赖方向：可依赖 {@code model}、{@code engine.event}（仅用于订阅事件）；
 * 不得依赖 {@code controller}、{@code service}、{@code engine}。
 * 更换供应商（如 DeepSeek 换别的模型）时只动这个包。
 *
 * <p>关键类（M1 / M2 起）：LlmClient（大模型调用）、HttpInvoker（HTTP 节点）、
 * SseEventHub（订阅 {@code engine.event} 的事件并维护 SseEmitter 连接）。
 */
package com.workflow.engine.infra;
