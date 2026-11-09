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
}
