/**
 * 数据库实体包：与数据库表一一对应的 PO（Persistent Object），只放字段 + 映射注解，不含业务逻辑。
 *
 * <p>表与类的对应关系（M1 落地，共 5 个）：
 * <ul>
 *   <li>{@code workflow_definitions} → WorkflowDefinition —— 工作流定义（图纸）</li>
 *   <li>{@code workflow_nodes} → WorkflowNode —— 节点（图纸上的方块）</li>
 *   <li>{@code workflow_edges} → WorkflowEdge —— 连线（图纸上的箭头）</li>
 *   <li>{@code workflow_executions} → WorkflowExecution —— 执行实例（每次"跑图纸"记一笔）</li>
 *   <li>{@code node_executions} → NodeExecution —— 节点执行明细（每个方块跑一次记一笔）</li>
 * </ul>
 *
 * <p><b>依赖方向</b>：只依赖 MyBatis-Plus 注解（{@code com.baomidou.mybatisplus.annotation.*}）、
 * Lombok 的 {@code @Data} 与 JDK 的 {@code java.time.LocalDateTime}，
 * <b>不依赖任何业务包</b>，这样上层（mapper / service）都能安全引用而不产生环路。
 *
 * <p><b>改动纪律</b>：表结构变更必须先改 {@code src/main/resources/schema.sql}（DDL 唯一事实源），
 * 再同步改本包实体 —— 顺序反了就会出现"实体有新字段、库里没这列"的运行期
 * {@code Unknown column} 报错。依据 docs/05-开发规范.md §3。
 *
 * <p>⚠️ 本包<b>只放"跟数据库列绑定"的对象</b>：接口入参放 {@code model/dto}、出参放 {@code model/vo}。
 * 两者混在一起的代价是 —— 给前端多返回一个计算字段，就要动实体、动 Mapper、动 SQL。
 */
package com.workflow.engine.model.entity;
