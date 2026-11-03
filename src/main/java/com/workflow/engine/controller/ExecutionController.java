package com.workflow.engine.controller;


import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.engine.sse.SseEventHub;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.service.ExecutionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/executions")
public class ExecutionController {
    private final ExecutionService executionService;
    private final SseEventHub hub;
    private final NodeExecutionMapper nodeExecutionMapper;
    public ExecutionController(ExecutionService executionService, SseEventHub hub, NodeExecutionMapper nodeExecutionMapper) {
        this.executionService = executionService;
        this.hub = hub;
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    @PostMapping
    public Map<String,Object> start(@RequestBody StartRequest req){
        if (req == null || req.workflowId() == null){
            throw new IllegalArgumentException("WorkflowId 不能为空");
        }
        long executionId = executionService.startExecution(req.workflowId(),req.input());
        return Map.of("executionId",executionId);
    }

    @GetMapping("/{id}")
    public Map<String,Object> details(@PathVariable long id){
        WorkflowExecution execution = executionService.getExecution(id);
        if (execution == null){
            throw new IllegalArgumentException("执行不存在: id=" + id);
        }

        List<NodeExecution> nodes = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId,id)
                        .orderByAsc(NodeExecution::getId)
        );
        return Map.of("execution",execution,"nodes",nodes);
    }

    @GetMapping
    public List<WorkflowExecution> history(@RequestParam Long workflowId,
                                           @RequestParam (defaultValue = "1") int page,
                                           @RequestParam (defaultValue = "20") int size){
        return executionService.listExecutions(workflowId,page,size);
    }

    @GetMapping(value = "/{id}/events",produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable long id){
        return hub.subscribe(id,0L);
    }

    public record StartRequest(Long workflowId,Map<String,Object> input){}

    @PostMapping("/{id}/cancel")
    public ResponseEntity<?> cancel(@PathVariable Long id){
        boolean triggered = executionService.cancelExecution(id);
        if (!triggered){
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message","执行已结束或不存在，无法取消","executionId",id));
        }
        return ResponseEntity.accepted().body(Map.of("executionId",id,"status","CANCELED"));
    }
}
