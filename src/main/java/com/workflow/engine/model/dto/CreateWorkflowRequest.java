package com.workflow.engine.model.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 创建工作流请求 DTO
 * 一次性提交工作流定义 + 所有节点 + 所有连线
 */
@Data
public class CreateWorkflowRequest {

    @NotBlank(message = "工作流名称不能为空")
    private String name;

    private String description;

    @NotEmpty(message = "至少需要一个节点")
    @Valid
    private List<NodeDTO> nodes;

    @Valid
    private List<EdgeDTO> edges;

    /**
     * 节点 DTO
     */
    @Data
    public static class NodeDTO {
        @NotBlank(message = "节点标识不能为空")
        private String nodeKey;

        @NotBlank(message = "节点名称不能为空")
        private String name;

        @NotBlank(message = "节点类型不能为空")
        private String nodeType;

        /** JSON 字符串 */
        private String config;

        private Integer positionX;
        private Integer positionY;
    }

    /**
     * 连线 DTO
     */
    @Data
    public static class EdgeDTO {
        @NotBlank(message = "起点节点标识不能为空")
        private String sourceNodeKey;

        @NotBlank(message = "终点节点标识不能为空")
        private String targetNodeKey;

        /** 条件节点的输出端口 */
        private String sourcePort;
    }
}
