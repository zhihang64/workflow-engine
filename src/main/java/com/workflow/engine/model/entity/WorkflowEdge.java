package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流连线实体，对应表 {@code workflow_edges}。
 *
 * <p><b>这一层是什么</b>：图纸上两个方块之间的「箭头」。有向图的一条边，
 * 从 {@code sourceNodeId} 指向 {@code targetNodeId}。引擎靠这些边做拓扑排序，
 * 决定节点的执行先后与分层（Kahn 算法）。
 *
 * <p><b>本表是"只增不改"的从属数据</b>：连线没有独立生命周期，
 * 完全依附于工作流 —— 表上是 {@code ON DELETE CASCADE}。
 * 另外它<b>没有 {@code updated_at} 列</b>，因为改连线的方式是删了重加，
 * 不存在"更新一条连线"这个动作。
 *
 * <p><b>命名提醒</b>：本类字段名刻意写成标准驼峰。
 * 若写成 {@code sourceNodeid}（小写 i 开头），MP 会推出列名
 * {@code source_nodeid}，与库里的 {@code source_node_id} 对不上，
 * 运行时报 {@code Unknown column}。
 */
@Data
@TableName("workflow_edges")
public class WorkflowEdge {

    /** 主键，数据库自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属工作流 id，外键指向 {@code workflow_definitions(id)}，级联删除。 */
    private Long workflowId;

    /**
     * 起点节点 id，外键指向 {@code workflow_nodes(id)}，级联删除。
     *
     * <p>Java 侧字段名 {@code sourceNodeId} → MP 推出 {@code source_node_id} ✓
     */
    private Long sourceNodeId;

    /** 终点节点 id，外键指向 {@code workflow_nodes(id)}，级联删除。 */
    private Long targetNodeId;

    /**
     * 起点节点的输出端口名，可空。
     *
     * <p><b>普通连线留空</b>，只有条件分支节点才需要填 —— 例如条件节点有
     * {@code "true"} 和 {@code "false"} 两个出口，靠这个字段区分"走哪条分支"。
     *
     * <p>Java 侧必须是驼峰 {@code sourcePort}（MP 推 {@code source_port}）。
     * 不能直接写下划线 {@code source_port}：虽然列名侥幸能对上，
     * 但违反 Java 命名规范，IDEA 会一直告警。
     */
    private String sourcePort;

    /**
     * 创建时间（{@code DATETIME(3)}），插入时由 MyMetaObjectHandler 填充。
     *
     * <p>本表没有 {@code updated_at}，所以这里只有 {@code FieldFill.INSERT}。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
