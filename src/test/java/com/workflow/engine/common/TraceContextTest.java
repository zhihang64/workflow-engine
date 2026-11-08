package com.workflow.engine.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TraceContext} 单元测试（V1.1 · D1）。
 *
 * <p><b>为什么这些测试值得写</b>：traceId 是全链路追踪的地基，一旦"设置了却取不到"
 * 或"清理了却残留"，线上表现是日志串线、排查失灵，而且是极难复现的那种 bug。
 * 这里把 ThreadLocal 与 MDC 的一致性、清理的彻底性钉死。
 */
@DisplayName("TraceContext 全链路追踪上下文")
class TraceContextTest {

    @AfterEach
    void tearDown() {
        // 每个用例后清理，避免 ThreadLocal 在测试线程间残留影响后续用例
        TraceContext.clear();
    }

    @Test
    @DisplayName("set 之后 get 能取到，且 MDC 同步写入")
    void setShouldBindToThreadLocalAndMdc() {
        TraceContext.set("trace-1-abcdef12");

        // 业务侧读 ThreadLocal
        assertThat(TraceContext.get()).isEqualTo("trace-1-abcdef12");
        // 日志侧读 MDC（logback %X{traceId} 就靠它）
        assertThat(MDC.get(TraceContext.MDC_KEY)).isEqualTo("trace-1-abcdef12");
    }

    @Test
    @DisplayName("clear 之后 ThreadLocal 与 MDC 都必须为空（防止日志串线）")
    void clearShouldRemoveBothThreadLocalAndMdc() {
        TraceContext.set("trace-2-deadbeef");
        TraceContext.clear();

        assertThat(TraceContext.get()).isNull();
        assertThat(MDC.get(TraceContext.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("未设置时 get 返回 null，不抛异常")
    void getWithoutSetShouldReturnNull() {
        assertThat(TraceContext.get()).isNull();
    }

    @Test
    @DisplayName("set(null/blank) 不生效，get 仍为 null（防止写入空 traceId）")
    void setNullOrBlankShouldBeIgnored() {
        TraceContext.set(null);
        assertThat(TraceContext.get()).isNull();

        TraceContext.set("   ");
        assertThat(TraceContext.get()).isNull();
    }

    @Test
    @DisplayName("generateForExecution 生成的 traceId 带 executionId 前缀且长度合规")
    void generateForExecutionShouldCarryExecutionIdPrefix() {
        String tid = TraceContext.generateForExecution(1001L);

        assertThat(tid).startsWith("trace-1001-");
        // trace-{id}-{8位随机}
        assertThat(tid).matches("trace-1001-[0-9a-f]{8}");
        assertThat(tid.length()).isLessThanOrEqualTo(64); // 不能超过库里 trace_id 列宽
    }

    @Test
    @DisplayName("当前线程已有 traceId 时，generateForExecution 必须复用而不是新造（否则链路断成两截）")
    void generateForExecutionShouldReuseExistingTraceId() {
        TraceContext.set("my-custom-trace-001");

        String tid = TraceContext.generateForExecution(1001L);

        assertThat(tid).isEqualTo("my-custom-trace-001");
    }

    @Test
    @DisplayName("generate 生成的 traceId 不超过列宽 64")
    void generateShouldFitColumn() {
        String tid = TraceContext.generate();
        assertThat(tid).startsWith("trace-");
        assertThat(tid.length()).isLessThanOrEqualTo(64);
    }
}
