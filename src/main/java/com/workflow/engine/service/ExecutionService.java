package com.workflow.engine.service;

import com.workflow.engine.model.dto.ExecutionReplayVO;
import com.workflow.engine.model.entity.WorkflowExecution;

import java.util.List;
import java.util.Map;

public interface ExecutionService {
    Long startExecution(Long workflowId, Map<String,Object> input);

    WorkflowExecution getExecution(Long executionId);

    List<WorkflowExecution> listExecutions(Long executionId,int page,int size);


    void cancel(Long executionId);

    boolean cancelExecution(Long executionId);

    /**
     * 执行链路回放（V1.1 · D2）：按真实时序把一次执行的每个节点重组成时间轴。
     *
     * <p>数据全部来自现有 {@code node_executions}（+ {@code workflow_edges} 补依赖关系），
     * 不重跑、不改库。执行不存在时抛 {@link com.workflow.engine.controller.WorkflowNotFoundException}（404/1003）。
     *
     * @param executionId 执行 id
     * @return 回放视图（含节点时序 + 依赖边）
     */
    ExecutionReplayVO replay(Long executionId);

    /**
     * 断点续跑（V1.1 · D3-4）：基于一次历史执行，新建一次执行，
     * 把历史里已 SUCCESS 的节点输出预填进新 {@code ExecutionContext}，
     * 让这些节点「复用、不重执行」，只真正重跑失败/未完成的节点。
     *
     * <p>返回新建的执行 id（异步跑）。源执行不存在抛 404/1003；
     * 源执行还在跑 / 已成功（无需续跑）等非法状态抛 {@link IllegalArgumentException}。
     *
     * @param sourceExecutionId 被续跑的源执行 id
     * @return 新执行 id
     */
    Long rerun(Long sourceExecutionId);

    /**
     * 单节点重试（V1.1 · D3-4）：仅当该节点在源执行中为 FAILED 时允许，
     * 新执行复用其它已 SUCCESS 节点的输出，把该节点的 retryCount 从旧值 +1 后重新单独跑。
     *
     * <p>返回新建的执行 id。源执行不存在 404/1003；目标节点不存在 / 非 FAILED 抛 IllegalArgumentException。
     *
     * @param sourceExecutionId 源执行 id
     * @param nodeKey           要重试的节点业务键
     * @return 新执行 id
     */
    Long retryNode(Long sourceExecutionId, String nodeKey);
}
