package com.workflow.engine.executor;

import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;

/**
 * 起始节点执行器 —— 工作流的入口。
 *
 * <p><b>它做什么</b>：把调度器渲染好的输入原样作为本节点的输出返回。
 * START 节点没有 config（{@code NodeType.requiresConfig()} 返回 false），
 * 所以传入的 input 就是工作流的全局输入。下游节点通过 {@code {{start}}} 即可引用到它。
 *
 * <p><b>为什么它几乎什么都不做</b>：START 的语义是「入口标记」——
 * 让 DAG 有一个明确的起点（便于拓扑分层识别根节点、也便于前端画布展示）。
 * 如果给它加逻辑（比如校验输入），它就变成了「校验节点」，
 * 那是 CONDITION 或其他节点的职责。<b>一个节点只干一件事。</b>
 *
 * <p><b>{@code @Component} 不能漏</b>：{@code DagScheduler} 靠构造器注入
 * {@code List<NodeExecutor>} 来收集所有执行器。漏标则本类不被注册，
 * 而编译器与启动过程都不会报错 —— 只有运行时 START 节点找不到执行器才失败。
 *
 * <p><b>与 {@link EndExecutor} 代码相同，为何不抽公共父类</b>：
 * 两者语义不同（一个是入口、一个是出口），将来很可能朝不同方向演化
 *（比如 START 要支持多种输入来源、END 要支持结果格式化）。
 * 为「现在看起来重复」而提前抽象属过度设计 —— <b>等第三次出现再说。</b>
 */
@Component
public class StartExecutor implements NodeExecutor {

    /**
     * @return 固定的 {@link NodeType#START}
     */
    @Override
    public NodeType type() {
        return NodeType.START;
    }

    /**
     * 把输入原样传出。
     *
     * @param input 调度器已渲染好的输入（START 无 config，即全局输入本身）
     * @return 成功结果，输出即 input
     */
    @Override
    public NodeResult execute(String input) {
        // 透传即可。注意不要写成 input == null ? "" : input：
        // NodeResult 的 output 字段允许 null，强行转空串会让下游分不清
        // 「真的没输入」和「输入是空字符串」这两种不同语义。
        return NodeResult.success(input, 0L);
    }
}
