package com.workflow.engine.model.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 工作流详情 VO（返回给前端）
 * 包含工作流元数据 + 节点列表 + 连线列表
 */
@Data
public class WorkflowDetailVO {

    private Long id;
    private String name;
    private String description;
    private String status;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    private List<NodeVO> nodes;
    private List<EdgeVO> edges;

    @Data
    public static class NodeVO {
        private Long id;
        private String nodeKey;
        private String name;
        private String nodeType;
        private String config;
        private Integer positionX;
        private Integer positionY;
    }

    @Data
    public static class EdgeVO {
        private Long id;
        private String sourceNodeKey;
        private String targetNodeKey;
        private String sourcePort;
    }
}
