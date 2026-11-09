package com.workflow.engine.model.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 回放视图 —— 单个节点在「一次执行」中的时序快照（V1.1 · D2 执行链路可回放）。
 *
 * <p><b>它是什么</b>：把 {@code node_executions} 里的一行，翻译成前端时间轴能直接画的一张卡。
 * 相对实体多了两样东西：{@code dependsOn}（它依赖哪些上游节点 key）和 {@code offsetMs}
 * （相对整次执行起点的时间偏移，用来横向摆位置）。
 *
 * <p><b>为什么单独建 VO 而不是直接把 {@code NodeExecution} 实体丢给前端</b>：
 * <ul>
 *   <li>实体是「库的样子」，VO 是「回放看到的样子」——多出的 dependsOn / offsetMs 是
 *       用边表和 started_at 现算出来的，不属于持久化数据；</li>
 *   <li>回放要按 {@code started_at} 重排并算偏移，这些派生逻辑放 VO 层，实体保持纯粹。</li>
 * </ul>
 *
 * <p><b>数据全部来自现有表</b>（node_executions + workflow_edges），不加表、不留冗余。
 */
@Data
public class ReplayNodeVO {

    /** 节点业务键（如 start / llm_1）。 */
    private String nodeKey;

    /** 节点类型（START/END/LLM/HTTP/CONDITION/…）。 */
    private String nodeType;

    /** 本次执行里该节点的终态：SUCCESS/FAILED/SKIPPED/CANCELLED/PENDING/RUNNING。 */
    private String status;

    /** 喂给该节点的输入（JSON 原文，前端自行 pretty）。 */
    private String input;

    /** 该节点的产出（JSON 原文）。 */
    private String output;

    /** 失败原因（可空）。 */
    private String errorMessage;

    /** 已重试次数（D3 节点重试会真正写它，回放先读出来）。 */
    private Integer retryCount;

    /** 节点开始时间（DATETIME(3)，可空）。 */
    private LocalDateTime startedAt;

    /** 节点结束时间（DATETIME(3)，可空）。 */
    private LocalDateTime finishedAt;

    /** 节点耗时（毫秒，可空）。 */
    private Integer durationMs;

    /**
     * 相对整次执行起点的毫秒偏移（= startedAt − 执行 startedAt）。
     *
     * <p>前端时间轴用它横向定位；无 startedAt（如被跳过/未跑的节点）时为 null。
     */
    private Long offsetMs;

    /**
     * 该节点依赖的上游节点 key 列表（来自 workflow_edges 的 source→target）。
     *
     * <p>回放前端据此画连线；即便上游节点被跳过，依赖关系也照实保留。
     */
    private List<String> dependsOn;
}
