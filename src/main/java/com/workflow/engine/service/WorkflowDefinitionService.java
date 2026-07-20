package com.workflow.engine.service;

import com.workflow.engine.model.dto.CreateWorkflowRequest;
import com.workflow.engine.model.vo.WorkflowDetailVO;

import java.util.List;

/**
 * 工作流定义 Service
 */
public interface WorkflowDefinitionService {

    /**
     * 创建工作流（包含节点和连线）
     */
    Long createWorkflow(CreateWorkflowRequest request);

    /**
     * 获取工作流详情（含节点和连线）
     */
    WorkflowDetailVO getWorkflowDetail(Long workflowId);

    /**
     * 获取工作流列表
     */
    List<WorkflowDetailVO> listWorkflows();

    /**
     * 更新工作流状态（DRAFT -> ACTIVE）
     */
    void updateStatus(Long workflowId, String status);


    void updateName(Long id, String name);
    /**
     * 删除工作流（级联删除节点和连线）
     */
    void deleteWorkflow(Long workflowId);
}
