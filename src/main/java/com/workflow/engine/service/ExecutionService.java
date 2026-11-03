package com.workflow.engine.service;

import com.workflow.engine.model.entity.WorkflowExecution;

import java.util.List;
import java.util.Map;

public interface ExecutionService {
    Long startExecution(Long workflowId, Map<String,Object> input);

    WorkflowExecution getExecution(Long executionId);

    List<WorkflowExecution> listExecutions(Long executionId,int page,int size);


    void cancel(Long executionId);

    boolean cancelExecution(Long executionId);
}
