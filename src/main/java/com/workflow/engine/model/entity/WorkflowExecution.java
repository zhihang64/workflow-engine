package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流执行记录实体
 * 每次用户触发工作流运行，生成一条记录
 */
@Data
@TableName("workflow_executions")
public class WorkflowExecution {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long workflowId;

    /** PENDING / RUNNING / SUCCESS / FAILED / CANCELLED */
    private String status;

    /** 输入参数，JSON 字符串 */
    private String input;

    /** 最终输出，JSON 字符串 */
    private String output;

    private String errorMessage;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** 执行耗时，毫秒 */
    private Integer durationMs;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
