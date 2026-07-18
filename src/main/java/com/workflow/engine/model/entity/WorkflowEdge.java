package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流连线实体
 * 定义节点之间的数据流向
 * 条件节点的 source_port 区分不同分支（如 true/false）
 */
@Data
@TableName("workflow_edges")
public class WorkflowEdge {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long workflowId;

    private Long sourceNodeId;

    private Long targetNodeId;

    /** 输出端口：条件节点为 "true"/"false"，普通节点为 null */
    private String sourcePort;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
