package com.workflow.engine.model.enums;

/**
 * 节点类型枚举
 * 每种类型对应一种执行策略（策略模式）
 */
public enum NodeType {
    START,       // 起始节点：接收用户输入
    LLM,         // LLM节点：调用大模型生成回答
    HTTP,        // HTTP节点：发送HTTP请求
    CONDITION,   // 条件节点：根据条件分支
    END;         // 结束节点：输出最终结果
}
