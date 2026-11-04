package com.workflow.engine.common;

import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.engine.CyclicGraphException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 全局异常处理器：把各类异常统一映射成 HTTP 状态码 + 业务错误码（对照 LLD §4.4）。
 *
 * <p>为什么集中在这里、而不是每个 Controller 里各自 try-catch：
 * 异常是横切关注点，集中一处才能「改一处、全接口生效」；散写必然漏、必然不一致。
 *
 * <pre>
 * 1001 / 400  参数校验失败（@Valid 不通过 / IllegalArgumentException）
 * 1002 / 400  DAG 校验失败（有环，CyclicGraphException）
 * 1003 / 404  工作流 / 执行不存在（WorkflowNotFoundException）
 * 1004 / 409  状态冲突（如已有执行记录时删除，IllegalStateException）
 * 2001 / 500  其它未预期异常（兜底）
 * </pre>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Bean Validation 校验失败（@Valid 未通过）：取第一条字段错误，返回 400 / 1001。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse("参数校验失败");
        return body(HttpStatus.BAD_REQUEST, 1001, msg);
    }

    /** 参数 / 业务数据错误（如 nodeKey 重复、连线引用了不存在的节点）：400 / 1001。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArg(IllegalArgumentException ex) {
        return body(HttpStatus.BAD_REQUEST, 1001, ex.getMessage());
    }

    /** DAG 校验失败（发布时检测到环）：400 / 1002。 */
    @ExceptionHandler(CyclicGraphException.class)
    public ResponseEntity<Map<String, Object>> handleCyclic(CyclicGraphException ex) {
        return body(HttpStatus.BAD_REQUEST, 1002, ex.getMessage());
    }

    /** 工作流 / 执行不存在：404 / 1003。 */
    @ExceptionHandler(WorkflowNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleWorkflowNotFound(WorkflowNotFoundException ex) {
        return body(HttpStatus.NOT_FOUND, 1003, ex.getMessage());
    }

    /** 状态冲突（如已有执行记录的删除）：409 / 1004。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(IllegalStateException ex) {
        return body(HttpStatus.CONFLICT, 1004, ex.getMessage());
    }

    /**
     * 兜底：其它未预期异常 → 500 / 2001。
     *
     * <p>Spring 会为「同类异常」选最具体的 handler，因此上面那些具体的 @ExceptionHandler(X.class)
     * 优先匹配，这里只兜剩下真正没被接住的异常（如 NPE）。完整堆栈走 log，前端只回简短消息。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception ex) {
        log.error("未预期异常", ex);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, 2001, "服务内部错误：" + ex.getMessage());
    }

    /** 拼统一响应体：{code, message}。 */
    private ResponseEntity<Map<String, Object>> body(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }
}
