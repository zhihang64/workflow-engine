package com.workflow.engine.executor;

import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;

/**
 * 结束节点执行器 —— 工作流的出口。
 *
 * <p><b>它做什么</b>：把收到的输入作为工作流的最终结果返回（透传）。
 *
 * <p><b>⚠️ {@code @Component} 不能漏</b>（本类最初漏写，已补）：
 * 漏了它编译器不报错、启动也不报错 —— Spring 只是<b>不注册这个 bean</b>。
 * 后果是运行时某个 END 节点找不到执行器才失败，排查时要绕一大圈。
 * 这是「能编译、能启动、结果错」的典型，属于最难定位的那类 bug。
 * 判断标准：<b>凡是需要被 Spring 收集的类（实现 {@code NodeExecutor} 的各执行器），
 * 都要标 {@code @Component}</b> —— 因为 {@code DagScheduler} 靠
 * 构造器注入 {@code List<NodeExecutor>} 来收集它们。
 *
 * <p><b>一个容易想歪的点</b>：END 节点<b>不负责</b>「汇总所有上游节点的输出」。
 * 上游想要汇总什么，由用户在 config 模板里通过 {@code {{nodeKey}}} 显式引用
 *（如 {@code "最终结果：{{llm_1}} / {{llm_2}}"}），
 * 由 {@code ExecutionContext.render()} 在<b>执行 END 之前</b>就拼好了。
 *
 * <p><b>为什么 END 不能自己去汇总</b>：
 * <ol>
 *   <li>执行器只拿到渲染后的输入字符串，拿不到 {@code ExecutionContext}，技术上做不到</li>
 *   <li>更重要 —— <b>「汇总什么」是业务意图，属节点配置（数据），不是执行逻辑（代码）</b>。
 *       硬编码在 END 里，用户就没法控制最终输出长什么样了</li>
 * </ol>
 * 值得记住的边界：<b>凡是用户应该能自己决定的东西，都不该硬编码在执行器里。</b>
 */
@Component
public class EndExecutor implements NodeExecutor {

    /**
     * @return 固定的 {@link NodeType#END}
     */
    @Override
    public NodeType type() {
        return NodeType.END;
    }

    /**
     * 把输入作为工作流最终结果返回。
     *
     * @param input 调度器已渲染好的输入（即 END 节点 config 模板渲染后的结果）
     * @return 成功结果，输出即 input
     */
    @Override
    public NodeResult execute(String input) {
        return NodeResult.success(input, 0L);
    }
}
