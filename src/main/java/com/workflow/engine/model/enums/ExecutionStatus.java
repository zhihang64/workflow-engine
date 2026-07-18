package com.workflow.engine.model.enums;

/**
 * 执行状态（工作流级别和节点级别共用）
 */
public enum ExecutionStatus {
    PENDING,    // 等待执行
    RUNNING,    // 正在执行
    SUCCESS,    // 执行成功
    FAILED,     // 执行失败
    CANCELLED,  // 已取消
    SKIPPED;    // 已跳过（条件分支未命中的节点）
}
