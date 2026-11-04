package com.workflow.engine.dto;

import com.workflow.engine.model.entity.WorkflowDefinition;

import java.util.List;

/**
 * 工作流详情视图对象（GET /api/workflows/{id} 的出参）。
 *
 * <p>= 定义本体 + 节点列表 + 连线列表；连线两端已反译回 nodeKey。
 *
 * @param definition 工作流定义（含 id/name/status/version/时间等）
 * @param nodes      节点列表
 * @param edges      连线列表
 */
public record WorkflowDetailVO(
        WorkflowDefinition definition,
        List<NodeDTO> nodes,
        List<EdgeDTO> edges
) {
}
