package com.workflow.engine.controller;

/**
 * 工作流（或执行）不存在异常。由 GlobalExceptionHandler 映射成 404 / 1003。
 *
 * <p>为什么要专门的异常、而不是直接返回 null：Controller 里「查不到」是异常语义
 * （请求的资源和预期不符），用异常中断流程，比一层层判 null 干净。
 */
public class WorkflowNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public WorkflowNotFoundException(String message) {
        super(message);
    }
}
