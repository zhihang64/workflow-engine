package com.workflow.engine.engine.event;




public record NodeStatusEvent(
        Long executionId,
        String nodeKey,
        String nodeType,
        String status,
        Long durationMs,
        long timestamp) {


}
