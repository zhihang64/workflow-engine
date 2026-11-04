package com.workflow.engine.service;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.model.entity.WorkflowDefinition;

import java.util.List;

/**
 * 工作流定义管理服务：定义的增删改查 + 发布前 DAG 校验。
 *
 * <p>实现类 {@code WorkflowServiceImpl} 负责 nodeKey ↔ 自增 id 的翻译与事务边界；
 * 接口只暴露业务语义（用 nodeKey、用状态字符串）。
 */
public interface WorkflowService {

    /**
     * 创建工作流（含节点、连线），事务性。
     *
     * @param request 创建请求（名称 + 节点 + 连线）
     * @return 新工作流 id
     */
    Long create(CreateWorkflowRequest request);

    /** 全量列出工作流定义（不含节点/连线明细）。 */
    List<WorkflowDefinition> list();

    /**
     * 查询详情（定义 + 节点 + 连线）。
     *
     * @param id 工作流 id
     * @return 详情；不存在返回 null（由 Controller 转 404）
     */
    WorkflowDetailVO detail(Long id);

    /**
     * 变更状态（发布 / 归档）。发布到 PUBLISHED 时会校验 DAG，不合法抛 CyclicGraphException。
     *
     * @param id           工作流 id
     * @param targetStatus 目标状态（如 PUBLISHED / ARCHIVED / DRAFT）
     */
    void updateStatus(Long id, String targetStatus);

    /**
     * 改名。
     *
     * @param id      工作流 id
     * @param newName 新名称
     */
    void updateName(Long id, String newName);

    /**
     * 删除工作流；若已有执行记录则拒绝（非法状态，409）。
     *
     * @param id 工作流 id
     */
    void delete(Long id);
}
