package com.workflow.engine.executor;

import com.workflow.engine.model.NodeResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ConditionExecutor} 的单元测试（纯单测，不启动 Spring）。
 *
 * <p><b>为什么写这个测试</b>：条件节点是「分支路由」的判定入口 —— 它把上游传来的字符串
 * 归一成 {@code "true"} / {@code "false"}，调度器再据此决定走哪条边。归一规则如果写歪
 *（比如把 "0" 当成为真），整条分支就走反，且不会报错，只是结果错。这里把真值判定表逐条锁死：
 * 空 / 空白 / "false" / "0"（忽略大小写）判为 false，其余非空字符串判为 true。
 */
class ConditionExecutorTest {

    private final ConditionExecutor executor = new ConditionExecutor();

    @Test
    @DisplayName("非空、非 false、非 0 的字符串判为 true")
    void truthyValues() {
        assertThat(executor.execute("hello").output()).isEqualTo("true");
        assertThat(executor.execute("1").output()).isEqualTo("true");
        assertThat(executor.execute("TRUE").output()).isEqualTo("true");
        assertThat(executor.execute("anything").output()).isEqualTo("true");
    }

    @Test
    @DisplayName("空、空白、false、0 判为 false")
    void falsyValues() {
        assertThat(executor.execute(null).output()).isEqualTo("false");
        assertThat(executor.execute("").output()).isEqualTo("false");
        assertThat(executor.execute("   ").output()).isEqualTo("false");
        assertThat(executor.execute("false").output()).isEqualTo("false");
        assertThat(executor.execute("FALSE").output()).isEqualTo("false");
        assertThat(executor.execute("0").output()).isEqualTo("false");
    }

    @Test
    @DisplayName("判定结果始终是 SUCCESS 状态（条件节点本身不算失败，只是给出真假）")
    void alwaysSucceeds() {
        NodeResult result = executor.execute("whatever");
        assertThat(result.isSuccess()).isTrue();
    }
}
