package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流定义实体，对应表 {@code workflow_definitions}。
 *
 * <p><b>这一层是什么</b>：工作流的「图纸」。它只描述"有哪些节点、谁连谁"，
 * 本身不产生运行记录；同一份图纸可以被反复执行，每次执行产生一条
 * {@link WorkflowExecution}。
 *
 * <p><b>为什么放在 model/entity 包</b>：实体类的字段与数据库列一一对应，
 * 表结构一改这里就要改。它与 {@code model/dto}（接口入参）、{@code model/vo}
 * （接口出参）分开存的好处是：给前端加个字段只动 dto/vo，
 * 不会牵动数据库映射，Mapper 与 SQL 都不受影响。
 *
 * <p><b>三个注解的分工</b>：
 * <ul>
 *   <li>{@code @Data} —— Lombok 生成 getter/setter/toString/equals，省掉样板代码</li>
 *   <li>{@code @TableName} —— 告诉 MyBatis-Plus 这个类对应哪张表，名字对不上就查不到</li>
 *   <li>{@code @TableId} —— 声明主键与主键生成策略，缺了它 MP 不提供 selectById/updateById</li>
 * </ul>
 *
 * <p><b>字段名与列名的映射规则</b>：MP 默认开启「驼峰转下划线」，
 * Java 的 {@code createdAt} 自动映射到列 {@code created_at}。
 * 所以 Java 侧必须严格用驼峰（每个单词首字母大写），写成 {@code createdat}
 * 这类全小写形式就会找不到列。
 */
@Data
@TableName("workflow_definitions")
public class WorkflowDefinition {

    /**
     * 主键。
     *
     * <p>{@code IdType.AUTO} 表示交给数据库的 AUTO_INCREMENT 生成（对应表上的
     * {@code BIGINT UNSIGNED NOT NULL AUTO_INCREMENT}）。
     * <b>这一行不能省</b>：MP 3.3.0 起默认策略是雪花算法，会往主键列显式插一个
     * 19 位数字，自增定义就白建了。
     *
     * <p>Java 的 {@code long} 没有无符号概念，所以用 {@code Long} 接收
     * {@code BIGINT UNSIGNED}。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 工作流名称（必填）。
     *
     * <p>列定义 {@code VARCHAR(100) NOT NULL}，业务上不能为空。
     */
    private String name;

    /**
     * 描述（可空）。
     *
     * <p>这是本表<b>唯一允许为 null 的业务字段</b> —— 描述可以不写。
     * Java 侧留 null 时，MP 默认策略（NOT_NULL）不会把该列写进 INSERT 语句，
     * 由数据库兜底。
     */
    private String description;

    /**
     * 状态：{@code DRAFT}（草稿）/ {@code ACTIVE}（已发布）/ {@code ARCHIVED}（已归档）。
     *
     * <p>列上写了 {@code DEFAULT 'DRAFT'}，Java 侧新建对象时留 null 即可 ——
     * INSERT 语句不会包含该列，由数据库自动填 DRAFT。
     */
    private String status;

    /**
     * 定义版本号，从 1 开始。
     *
     * <p>注意与 {@link WorkflowExecution} 的 {@code version} 区分：
     * 那个是<b>乐观锁版本</b>（从 0 开始、每次更新 +1、用于并发控制）；
     * 这个是<b>业务版本</b>，标记图纸改到第几版了。
     */
    private Integer version;

    /**
     * 创建时间（{@code DATETIME(3)}，毫秒精度）。
     *
     * <p>{@code FieldFill.INSERT} 只是<b>声明</b>「插入时由应用层填充」，
     * 真正的填充动作由 {@code MyMetaObjectHandler} 完成。
     *
     * <p><b>为什么数据库已经有 {@code DEFAULT CURRENT_TIMESTAMP(3)} 还要这个</b>：
     * 纯靠数据库默认值的话，INSERT 之后内存里的对象 {@code createdAt} 还是 null，
     * 想立刻打一条带时间的日志就得回查一次数据库。应用层填充让"插入后马上拿到时间"，
     * 省一次查询；数据库的默认值作为双保险保留。
     *
     * <p><b>注意</b>：带 {@code fill} 的字段会被 MP 强制写进 INSERT 语句
     * （源码 {@code TableFieldInfo#getInsertSqlColumnMaybeIf} 里 {@code withInsertFill}
     * 直接 return，不套 {@code <if>} 判空），所以<b>没有 Handler 时会插 NULL</b>，
     * 撞上 {@code NOT NULL} 约束就报 1048。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    /**
     * 更新时间（{@code DATETIME(3)}）。
     *
     * <p>{@code INSERT_UPDATE} 表示插入和更新时都要填充 —— 每次改这行，
     * {@code updatedAt} 都会自动刷新，业务代码不用手写 {@code setUpdatedAt(now())}，
     * 也不再需要数据库的 {@code ON UPDATE CURRENT_TIMESTAMP(3)} 兜底。
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
