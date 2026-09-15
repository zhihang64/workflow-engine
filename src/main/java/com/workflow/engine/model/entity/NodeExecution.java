package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 节点执行明细实体，对应表 {@code node_executions}。
 *
 * <p><b>这一层是什么</b>：粒度最细的流水 —— {@link WorkflowExecution} 是"整张图纸跑了一次"，
 * 本表是"其中的某个方块跑了一次"。一个执行记录对应 N 条本表记录，N = 实际跑到的节点数。
 *
 * <p><b>为什么把 nodeKey / nodeType 冗余存两份</b>：
 * 本表已经从 {@link WorkflowNode} 拿到了 {@code nodeId}，本来可以通过 id 连表查出名称与类型。
 * 但节点定义随时可能被改甚至被删，而执行历史是审计数据必须长期可读。
 * 所以这里把"当时的" {@code nodeKey} 和 {@code nodeType} <b>复制快照</b>下来，
 * 做到<b>不 join 也能读懂历史</b>。
 *
 * <p><b>由此推出的设计决策</b>：{@code nodeId} <b>刻意不建外键</b>。
 * 既然历史可读性已由冗余字段保证，就不需要引用完整性约束；
 * 建了反而会出问题 —— 若为 CASCADE，删图纸会连历史一起抹掉；
 * 若为 RESTRICT（默认），则"有执行历史的工作流永远删不掉"（实测 {@code ERROR 1451}）。
 * 因此这里只留普通索引 {@code idx_node_id}。
 *
 * <p><b>与 workflow_executions 的区别</b>：本表 {@code executionId} <b>建了</b>外键且带
 * {@code ON DELETE CASCADE} —— 因为明细依附于所属执行记录，执行记录没了，明细留着也没意义。
 * 判断准则：看这条边两端是不是"一起生、一起死"。
 */
@Data
@TableName("node_executions")
public class NodeExecution {

    /** 主键，数据库自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属工作流执行记录 id。
     *
     * <p>外键 {@code fk_node_exec_execution} 带 {@code ON DELETE CASCADE}：
     * 删执行记录时，它的节点明细一并清理。
     */
    private Long executionId;

    /**
     * 对应的节点定义 id。
     *
     * <p><b>无外键</b>，只有索引 —— 理由见类注释（历史必须独立于图纸存活）。
     */
    private Long nodeId;

    /**
     * 节点业务键快照，如 {@code start}、{@code llm_1}。
     *
     * <p>执行当时从 {@link WorkflowNode#getNodeKey()} 复制而来，与节点定义解耦。
     */
    private String nodeKey;

    /**
     * 节点类型快照，如 {@code START} / {@code LLM} / {@code END}。
     *
     * <p>执行当时从 {@link WorkflowNode#getNodeType()} 复制而来。
     */
    private String nodeType;

    /**
     * 本次节点执行状态：
     * {@code PENDING} / {@code RUNNING} / {@code SUCCESS} / {@code FAILED} / {@code SKIPPED}
     * （{@code SKIPPED} = 上游失败导致本节点被跳过）。
     *
     * <p>列上 {@code DEFAULT 'PENDING'}。
     */
    private String status;

    /** 喂给本节点的输入（JSON），可空。用 {@code String} 的理由同其他实体。 */
    private String input;

    /** 本节点产出的输出（JSON），可空。 */
    private String output;

    /** 失败原因（{@code TEXT}），可空。 */
    private String errorMessage;

    /**
     * 已重试次数，默认 0。
     *
     * <p>节点失败后引擎按策略重试，每重试一次 +1，用于判断是否达到上限。
     */
    private Integer retryCount;

    /**
     * 本节点开始执行时间（{@code DATETIME(3)}），可空。
     *
     * <p><b>刻意不加 {@code fill}</b>：加了会在记录创建瞬间就写入当前时间，
     * "还没跑"和"正在跑"就分不清了。由引擎在真正开始该节点时手动写入。
     */
    private LocalDateTime startedAt;

    /**
     * 本节点结束时间（{@code DATETIME(3)}），可空。
     *
     * <p>同样不能加 {@code fill}，由引擎在节点收尾时手动写入。
     */
    private LocalDateTime finishedAt;

    /**
     * 本节点耗时（毫秒），可空。
     *
     * <p>字段名必须是 {@code durationMs}（大写 M）—— 写成 {@code durationms}
     * 会被 MP 推成列名 {@code durationms}，与库里的 {@code duration_ms} 对不上。
     */
    private Integer durationMs;

    /**
     * 记录创建时间（{@code DATETIME(3)}），插入时由 MyMetaObjectHandler 填充。
     *
     * <p>本表唯一需要自动填充的时间字段。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
