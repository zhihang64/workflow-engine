package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流节点实体
 * config 字段存储 JSON，不同节点类型有不同结构：
 * - LLM:     {"model": "deepseek-chat", "prompt": "请总结以下内容: {{input}}", "temperature": 0.3}
 * - HTTP:    {"method": "POST", "url": "https://...", "headers": {...}, "body": "..."}
 * - CONDITION: {"expression": "input.contains('紧急')", "truePort": "是", "falsePort": "否"}
 * - START:   {"inputSchema": {...}}
 * - END:     {"outputKey": "result"}
 */
@Data
@TableName("workflow_nodes")
public class WorkflowNode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long workflowId;

    /** 节点标识，工作流内唯一，如 "node_1" */
    private String nodeKey;

    private String name;

    /** START / LLM / HTTP / CONDITION / END */
    private String nodeType;

    /** 节点配置，JSON 字符串 */
    private String config;

    private Integer positionX;

    private Integer positionY;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
