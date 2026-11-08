package com.workflow.engine.common;

import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.engine.CyclicGraphException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器：把各类异常统一映射成 HTTP 状态码 + 统一响应体 {@link ApiResponse}（对照 LLD §4.4）。
 *
 * <p>为什么集中在这里、而不是每个 Controller 里各自 try-catch：
 * 异常是横切关注点，集中一处才能「改一处、全接口生效」；散写必然漏、必然不一致。
 *
 * <pre>
 * 1001 / 400  参数校验失败（@Valid 不通过 / IllegalArgumentException / 缺参数 / 类型不匹配 / body 不可解析）
 * 1002 / 400  DAG 校验失败（有环，CyclicGraphException）
 * 1003 / 404  工作流 / 执行 / 资源不存在（WorkflowNotFoundException / NoResourceFoundException）
 * 1004 / 409  状态冲突（如已有执行记录时删除，IllegalStateException）
 * 1005 / 405  方法不被支持（HttpRequestMethodNotSupportedException）
 * 2001 / 500  其它未预期异常（兜底）
 * </pre>
 *
 * <p>统一输出 {@link ApiResponse}（code/message/data/timestamp），与 {@link ApiResponseAdvice}
 * 包装成功响应的结构一致，前端一套拦截器即可处理全部接口。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Bean Validation 校验失败（@Valid 未通过）：取第一条字段错误，返回 400 / 1001。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse("参数校验失败");
        return fail(HttpStatus.BAD_REQUEST, 1001, msg);
    }

    /** 参数 / 业务数据错误（如 nodeKey 重复、连线引用了不存在的节点）：400 / 1001。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArg(IllegalArgumentException ex) {
        return fail(HttpStatus.BAD_REQUEST, 1001, ex.getMessage());
    }

    /** 缺少必填查询参数：400 / 1001。 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        return fail(HttpStatus.BAD_REQUEST, 1001, "缺少必填参数：" + ex.getParameterName());
    }

    /** 参数类型不匹配（如 id 传了非数字）：400 / 1001。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return fail(HttpStatus.BAD_REQUEST, 1001, "参数 [" + ex.getName() + "] 类型不正确");
    }

    /** 请求体无法解析（JSON 格式错误）：400 / 1001。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(HttpMessageNotReadableException ex) {
        return fail(HttpStatus.BAD_REQUEST, 1001, "请求体格式错误，无法解析");
    }

    /** DAG 校验失败（发布时检测到环）：400 / 1002。 */
    @ExceptionHandler(CyclicGraphException.class)
    public ResponseEntity<ApiResponse<Void>> handleCyclic(CyclicGraphException ex) {
        return fail(HttpStatus.BAD_REQUEST, 1002, ex.getMessage());
    }

    /** 工作流 / 执行不存在：404 / 1003。 */
    @ExceptionHandler(WorkflowNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleWorkflowNotFound(WorkflowNotFoundException ex) {
        return fail(HttpStatus.NOT_FOUND, 1003, ex.getMessage());
    }

    /** 静态资源 / 未知路径不存在：404 / 1003。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        return fail(HttpStatus.NOT_FOUND, 1003, "资源不存在：" + ex.getResourcePath());
    }

    /** 状态冲突（如已有执行记录的删除）：409 / 1004。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleConflict(IllegalStateException ex) {
        return fail(HttpStatus.CONFLICT, 1004, ex.getMessage());
    }

    /** HTTP 方法不支持：405 / 1005。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return fail(HttpStatus.METHOD_NOT_ALLOWED, 1005, "不支持的请求方法：" + ex.getMethod());
    }

    /**
     * 兜底：其它未预期异常 → 500 / 2001。
     *
     * <p>Spring 会为「同类异常」选最具体的 handler，因此上面那些具体的 @ExceptionHandler(X.class)
     * 优先匹配，这里只兜剩下真正没被接住的异常（如 NPE）。完整堆栈走 log，前端只回简短消息。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception ex) {
        log.error("未预期异常", ex);
        return fail(HttpStatus.INTERNAL_SERVER_ERROR, 2001, "服务内部错误：" + ex.getMessage());
    }

    /** 拼统一响应体：ApiResponse{code, message, data=null, timestamp}。 */
    private ResponseEntity<ApiResponse<Void>> fail(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status).body(ApiResponse.fail(code, message));
    }
}
