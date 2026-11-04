package com.workflow.engine.controller;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.model.entity.WorkflowDefinition;
import com.workflow.engine.service.WorkflowService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 工作流定义管理 REST 接口（对照 LLD §4.1，共 6 个端点）。
 *
 * <pre>
 * POST   /api/workflows                 创建（201 + {id}）
 * GET    /api/workflows                 列表
 * GET    /api/workflows/{id}            详情（定义+节点+连线）
 * PUT    /api/workflows/{id}/status     发布 / 归档（发布前校验 DAG）
 * PUT    /api/workflows/{id}/name       改名
 * DELETE /api/workflows/{id}            删除（有执行记录时 409）
 * </pre>
 *
 * <p>本层只做「协议适配」（收参数、转调用、包响应），业务规则全在 WorkflowService；
 * 业务异常的 HTTP 映射统一交给 GlobalExceptionHandler。
 */
@RestController
@RequestMapping("/api/workflows")
public class WorkflowDefinitionController {

    private final WorkflowService workflowService;

    public WorkflowDefinitionController(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    /** 创建：@Valid 校验请求体，成功返回 201 + {id}。 */
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateWorkflowRequest request) {
        Long id = workflowService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    /** 列表：返回全部定义。 */
    @GetMapping
    public List<WorkflowDefinition> list() {
        return workflowService.list();
    }

    /** 详情：查不到则抛 WorkflowNotFoundException → 404。 */
    @GetMapping("/{id}")
    public WorkflowDetailVO detail(@PathVariable Long id) {
        WorkflowDetailVO vo = workflowService.detail(id);
        if (vo == null) {
            throw new WorkflowNotFoundException("工作流不存在：id=" + id);
        }
        return vo;
    }

    /** 发布 / 归档：status 走 query 参数，如 ?status=PUBLISHED。 */
    @PutMapping("/{id}/status")
    public Map<String, Object> updateStatus(@PathVariable Long id, @RequestParam String status) {
        workflowService.updateStatus(id, status);
        return Map.of("id", id, "status", status);
    }

    /** 改名：name 走 query 参数；空名在入口就拦掉（400 / 1001）。 */
    @PutMapping("/{id}/name")
    public Map<String, Object> updateName(@PathVariable Long id, @RequestParam String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("新名称不能为空");
        }
        workflowService.updateName(id, name);
        return Map.of("id", id, "name", name);
    }

    /** 删除：成功返回 204；有执行记录时服务层抛 IllegalStateException → 409。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        workflowService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
