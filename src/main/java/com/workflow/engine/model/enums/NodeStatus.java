package com.workflow.engine.model.enums;

/**
 * 单个节点的执行状态。
 *
 * <p>分成两组：
 * <ul>
 *   <li><b>进行中</b>：{@link #PENDING}、{@link #RUNNING}</li>
 *   <li><b>终态</b>（不会再变）：{@link #SUCCESS}、{@link #FAILED}、{@link #SKIPPED}、{@link #CANCELLED}</li>
 * </ul>
 *
 * <p>为什么用枚举而不是字符串常量：写错时编译期就报错（字符串要等到运行时才炸）、
 * 可以被 switch 穷举、IDE 能自动补全可选值。
 */
public enum NodeStatus {

    /** 已入队、等待执行 */
    PENDING,

    /** 正在执行 */
    RUNNING,

    /** 执行成功 */
    SUCCESS,

    /** 执行失败（异常或返回错误） */
    FAILED,

    /** 已跳过（如上游失败、条件分支未命中） */
    SKIPPED,

    /** 已取消（整条工作流被中止时，尚未执行的节点标记为此状态） */
    CANCELLED;

    /**
     * 是否为「终态」—— 到了这几个状态节点就不会再变了。
     *
     * <p>调度器靠它判断「这个节点是否可以收工」，避免重复调度一个已经结束的节点。
     *
     * @return true 表示已经是终态
     */
    public boolean isCompleted() {
        return this == SUCCESS || this == FAILED || this == SKIPPED || this == CANCELLED;
    }
}
