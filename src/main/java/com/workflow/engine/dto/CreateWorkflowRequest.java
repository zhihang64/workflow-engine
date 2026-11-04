package com.workflow.engine.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 创建工作流的请求体。校验由 Bean Validation（@Valid）在 Controller 入口完成，
 * 不通过会抛 MethodArgumentNotValidException，被 GlobalExceptionHandler 转成 400 / 1001。
 *
 * @param name        工作流名称，不能为空
 * @param description 描述（可空）
 * @param nodes       节点列表，至少 1 个；@Valid 会级联校验每个 NodeDTO
 * @param edges       连线列表（可空——单节点工作流没有连线）
 */
public record CreateWorkflowRequest(
        @NotBlank(message = "工作流名称不能为空")
        String name,

        String description,

        @NotEmpty(message = "至少要有 1 个节点")
        @Valid
        List<NodeDTO> nodes,

        @Valid
        List<EdgeDTO> edges
) {
}
