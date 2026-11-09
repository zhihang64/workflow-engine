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

    /**
     * 执行链路回放（V1.1 · D2）：把一次执行的每个节点按时序 + 依赖关系重组为时间轴。
     *
     * <p>与 {@link #details(long)} 的区别：details 是「原始明细表按 id 排」，回放是「按真实
     * 开始时间排 + 算出相对偏移 offsetMs + 补出 dependsOn 上游依赖」，前端据此直接画甘特式时间轴。
     * 数据全部来自 node_executions / workflow_edges，不重跑、不改库。
     */
    @GetMapping("/{id}/replay")
    public com.workflow.engine.model.dto.ExecutionReplayVO replay(@PathVariable long id){
        return executionService.replay(id);
    }

    public record StartRequest(Long workflowId,Map<String,Object> input){}

    /**
     * 断点续跑（V1.1 · D3-4）：基于一次失败/取消的历史执行，新建一次执行，
     * 复用其中已 SUCCESS 节点的输出，只真正重跑失败/未完成的节点。返回新执行 id。
     */
    @PostMapping("/{id}/rerun")
    public Map<String,Object> rerun(@PathVariable long id){
        long newExecutionId = executionService.rerun(id);
        return Map.of("executionId", newExecutionId, "sourceExecutionId", id);
    }

    /**
     * 单节点重试（V1.1 · D3-4）：仅当该节点在源执行中为 FAILED 时允许，
     * 复用其它已 SUCCESS 节点的输出，将该节点 retryCount +1 后重新执行。返回新执行 id。
     */
    @PostMapping("/{id}/nodes/{nodeKey}/retry")
    public Map<String,Object> retryNode(@PathVariable long id, @PathVariable String nodeKey){
        long newExecutionId = executionService.retryNode(id, nodeKey);
        return Map.of("executionId", newExecutionId, "sourceExecutionId", id, "retryNode", nodeKey);
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<?> cancel(@PathVariable Long id){
        boolean triggered = executionService.cancelExecution(id);
        if (!triggered){
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message","执行已结束或不存在，无法取消","executionId",id));
        }
        return ResponseEntity.accepted().body(Map.of("executionId",id,"status","CANCELED"));
    }
}
