package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流定义实体
 * 一个工作流 = 一个有向无环图(DAG)
 */
@Data
@TableName("workflow_definitions")
public class WorkflowDefinition {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String description;

    /** DRAFT / ACTIVE / ARCHIVED */
    private String status;

    private Integer version;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
