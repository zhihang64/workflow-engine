package com.workflow.engine.service;

import java.util.Map;

public interface ExecutionService {
    Long startExecution(Long workflowId, Map<String,Object> input);
}
