package com.workflow.engine.engine.event;

public record ExecutionStatusEvent(
        Long executionId,
        String status,
        String errorNode,
        String errorMessage,
        long timestamp
) {
}
