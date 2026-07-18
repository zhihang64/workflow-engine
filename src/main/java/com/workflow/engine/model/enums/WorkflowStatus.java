package com.workflow.engine.model.enums;

/**
 * 工作流定义状态
 */
public enum WorkflowStatus {
    DRAFT,      // 草稿：编辑中，不可执行
    ACTIVE,     // 激活：可执行
    ARCHIVED;   // 归档：不再使用
}
