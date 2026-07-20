package com.workflow.engine.controller;

import com.workflow.engine.model.dto.CreateWorkflowRequest;
import com.workflow.engine.model.vo.WorkflowDetailVO;
import com.workflow.engine.service.WorkflowDefinitionService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 工作流定义 Controller
 * 提供工作流的 CRUD 接口
 */
@RestController
@RequestMapping("/api/workflows")
public class WorkflowController {

    private final WorkflowDefinitionService workflowService;

    public WorkflowController(WorkflowDefinitionService workflowService) {
        this.workflowService = workflowService;
    }

    /**
     * 创建工作流
     * POST /api/workflows
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> createWorkflow(@Valid @RequestBody CreateWorkflowRequest request) {
        Long id = workflowService.createWorkflow(request);
        return ResponseEntity.ok(Map.of("code", 200, "message", "创建成功", "id", id));
    }

    /**
     * 获取工作流详情
     * GET /api/workflows/{id}
     */
    @GetMapping("/{id}")
    public ResponseEntity<WorkflowDetailVO> getWorkflow(@PathVariable Long id) {
        return ResponseEntity.ok(workflowService.getWorkflowDetail(id));
    }

    /**
     * 获取工作流列表
     * GET /api/workflows
     */
    @GetMapping
    public ResponseEntity<List<WorkflowDetailVO>> listWorkflows() {
        return ResponseEntity.ok(workflowService.listWorkflows());
    }

    /**
     * 更新工作流状态
     * PUT /api/workflows/{id}/status?status=ACTIVE
     */
    @PutMapping("/{id}/status")
    public ResponseEntity<Map<String, Object>> updateStatus(
            @PathVariable Long id,
            @RequestParam String status) {
        workflowService.updateStatus(id, status);
        return ResponseEntity.ok(Map.of("code", 200, "message", "状态更新成功"));
    }



    @PutMapping("/{id}/name")
    public ResponseEntity<Map<String, Object>> updateName(
            @PathVariable Long id,
            @RequestBody Map<String, String> request) {
        String name = request.get("name");
        workflowService.updateName(id, name);
        return ResponseEntity.ok(Map.of("code", 200, "message", "名称更新成功"));
    }

    /**
     * 删除工作流
     * DELETE /api/workflows/{id}
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> deleteWorkflow(@PathVariable Long id) {
        workflowService.deleteWorkflow(id);
        return ResponseEntity.ok(Map.of("code", 200, "message", "删除成功"));
    }
}
