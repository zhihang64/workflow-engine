package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流节点实体，对应表 {@code workflow_nodes}。
 *
 * <p><b>这一层是什么</b>：图纸上的一个个「方块」。一个工作流由若干节点组成，
 * 节点之间用 {@link WorkflowEdge} 连线。节点只描述"我要跑什么"，
 * 具体跑起来记在 {@link NodeExecution} 里。
 *
 * <p><b>与 workflow_definitions 的关系</b>：多对一。表上有外键
 * {@code fk_nodes_workflow} 指向 {@code workflow_definitions(id)}，
 * 且带 {@code ON DELETE CASCADE} —— 删掉工作流，它的节点跟着一起消失
 * （图纸和方块本来就该同生共死）。
 *
 * <p><b>复合唯一键</b>：表上有 {@code uk_workflow_node_key (workflow_id, node_key)}，
 * 意思是"同一个工作流内 {@code nodeKey} 不能重名"，但不同工作流之间可以重名
 * （每个工作流的起始节点都可以叫 {@code start}）。
 */
@Data
@TableName("workflow_nodes")
public class WorkflowNode {

    /** 主键，数据库自增（{@code IdType.AUTO}，不能用 MP 默认的雪花算法）。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属工作流 id。
     *
     * <p>外键指向 {@code workflow_definitions(id)}。Java 侧只存 id，
     * 不存整个对象 —— 需要名称等信息时再查一次，避免实体之间互相持有造成环路。
     */
    private Long workflowId;

    /**
     * 节点在所属工作流内的业务标识，如 {@code start}、{@code llm_1}、{@code end}。
     *
     * <p>它和 {@code id} 的区别很重要：
     * <ul>
     *   <li>{@code id} 是数据库主键，全局唯一，但它是自增数字，不表达含义</li>
     *   <li>{@code nodeKey} 是业务键，只在同一个工作流内唯一，人看得懂</li>
     * </ul>
     * 引擎执行记录（{@link NodeExecution}）里会冗余存一份 {@code nodeKey}，
     * 这样即使节点定义被删掉，历史记录仍然能看懂"当时跑的是哪个方块"。
     */
    private String nodeKey;

    /** 节点显示名称（必填），如"调用大模型润色"。 */
    private String name;

    /**
     * 节点类型，决定由哪个执行器来处理：
     * {@code START} / {@code END} / {@code LLM} / {@code HTTP} / {@code CONDITION} 等。
     *
     * <p>引擎按这个字符串查策略表找到对应执行器（策略模式），
     * 后续会抽出 Java 枚举 {@code model.enums.NodeType} 来替代裸字符串。
     */
    private String nodeType;

    /**
     * 节点配置（JSON）。字段随 {@code nodeType} 不同，完整 schema 以
     * docs/04-详细设计说明书-LLD.md §2.4 为准。例如 LLM 节点：
     * {@code {"model": "deepseek-chat", "promptTemplate": "总结以下内容：{{node_1}}", "temperature": 0.7}}；
     * HTTP 节点是 {@code method/url/headers/bodyTemplate}；CONDITION 节点是 {@code expression}。
     * 超时与重试的通用字段（{@code timeoutMs} / {@code maxRetry} / {@code backoffBase}）
     * 也塞在这个 JSON 里，不单开数据库列。
     *
     * <p><b>可空</b>：START / END 这类节点没有配置。
     *
     * <p><b>为什么用 String 而不是 Map</b>：列类型是 MySQL 的 {@code JSON}，
     * 但本项目 Boot 4 内置的是 <b>Jackson 3</b>（包名已从 {@code com.fasterxml.jackson}
     * 改为 {@code tools.jackson}），而 MyBatis-Plus 的类型处理器是按 Jackson 2 编译的。
     * 先用 {@code String} 把链路跑通（需要时用 ObjectMapper 手动解析），
     * 等引擎频繁解析 JSON 时再评估是否换 {@code JacksonTypeHandler}。
     * <b>先排除不确定因素，再谈优雅。</b>
     */
    private String config;

    /**
     * 画布横坐标（前端展示用），可空。
     *
     * <p>Java 字段名 {@code positionX} 经 MP 驼峰转下划线后恰好是
     * {@code position_x}，与列名一致。
     */
    private Integer positionX;

    /** 画布纵坐标（前端展示用），可空。 */
    private Integer positionY;

    /**
     * 创建时间（{@code DATETIME(3)}），插入时由 MyMetaObjectHandler 填充。
     *
     * <p>带 {@code fill} 的字段会被 MP 强制写进 INSERT 语句，所以必须存在对应的
     * {@code MetaObjectHandler}，否则会插 NULL 撞 {@code NOT NULL} 约束。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    /** 更新时间，插入与更新时都自动填充（节点改名、改配置时无需手动维护）。 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
