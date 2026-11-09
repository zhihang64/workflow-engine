package com.workflow.engine.model.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 回放视图 —— 一次执行的完整「时间轴」（V1.1 · D2 执行链路可回放）。
 *
 * <p><b>它回答的问题</b>：这一次执行，每个节点按真实先后顺序、分别在什么时候、
 * 花了多久、吃进了什么、吐出了什么、成功还是失败？—— 这就是 Dify 那种「黑盒执行」最缺的
 * 可观测能力：出错不再只能靠翻日志猜。
 *
 * <p><b>为什么能「引擎零改动」做到</b>：{@code node_executions} 表早已把 input/output/
 * error_message/started_at/finished_at/duration_ms 全存了，回放只是「按时序重组」——
 * 一个查询 + 一个映射，不碰引擎主干，不加表。
 */
@Data
public class ExecutionReplayVO {

    /** 执行 id。 */
    private Long executionId;

    /** 所属工作流 id。 */
    private Long workflowId;

    /** 整次执行的终态：SUCCESS/FAILED/RUNNING/CANCELLED…。 */
    private String status;

    /** 执行入参（JSON 原文）。 */
    private String input;

    /** 最终输出（JSON 原文）。 */
    private String output;

    /** 整次执行的失败原因（可空）。 */
    private String errorMessage;

    /** 执行开始时间。 */
    private LocalDateTime startedAt;

    /** 执行结束时间（可空）。 */
    private LocalDateTime finishedAt;

    /** 整次执行耗时（毫秒，可空）。 */
    private Integer durationMs;

    /** 全链路追踪 id（V1.1 D1 已落库，回放一并带出，方便对日志）。 */
    private String traceId;

    /**
     * 节点时间轴，已按 {@code startedAt} 升序（无 startedAt 的按 id 兜底）。
     *
     * <p>顺序即真实执行先后；同层并行节点会按各自真实开始时间交错出现。
     */
    private List<ReplayNodeVO> nodes;
}
