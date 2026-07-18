package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 节点执行记录实体
 * 工作流执行过程中，每个节点的独立执行记录
 * 用于追踪每个节点的输入、输出和耗时
 */
@Data
@TableName("node_executions")
public class NodeExecution {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long executionId;

    private Long nodeId;

    /** 冗余字段，方便查询 */
    private String nodeKey;

    /** 冗余字段，方便查询 */
    private String nodeType;

    /** PENDING / RUNNING / SUCCESS / FAILED / SKIPPED */
    private String status;

    private String input;

    private String output;

    private String errorMessage;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private Integer durationMs;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
