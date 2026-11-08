package com.workflow.engine.model.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作流执行记录实体，对应表 {@code workflow_executions}。
 *
 * <p><b>这一层是什么</b>：一次「跑图纸」的流水。点一次"运行"，就产生一条本表记录；
 * 里面每个方块各跑一次，各产生一条 {@link NodeExecution}。
 *
 * <p><b>与定义层的关系（重要）</b>：本表 {@code workflowId} <b>刻意不建外键</b>。
 * 原因是执行记录是<b>审计数据</b>，必须独立于图纸存在 —— 图纸删了，
 * "上个月跑过 30 次、失败 2 次"这段历史还得留着。
 * 若建了外键（无论 CASCADE 还是 RESTRICT），要么历史被一起抹掉，
 * 要么图纸永远删不掉（实测 {@code ERROR 1451}）。
 * 因此本表的 {@code workflowId} 只是个普通 {@code KEY}，不做引用完整性约束。
 *
 * <p><b>关于 version 字段</b>：这是<b>乐观锁版本</b>（默认 0，每次更新 +1），
 * 用于并发控制 —— 两个线程同时改同一条执行记录时，后写的会发现版本号已变而失败重试。
 * 不要与 {@link WorkflowDefinition} 里那个"业务版本号"混淆。
 */
@Data
@TableName("workflow_executions")
public class WorkflowExecution {

    /** 主键，数据库自增。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 被执行的（当时那份）工作流 id。
     *
     * <p>普通索引 {@code idx_workflow_id}，<b>无外键</b>，理由见类注释。
     */
    private Long workflowId;

    /**
     * 执行状态：{@code PENDING}（已创建待跑）/ {@code RUNNING}（执行中）
     * / {@code SUCCESS}（成功）/ {@code FAILED}（失败）/ {@code CANCELLED}（已取消）。
     *
     * <p>列上 {@code DEFAULT 'PENDING'}，Java 侧留 null 即可。
     */
    private String status;

    /**
     * 本次执行的输入参数（JSON），可空。
     *
     * <p>用 {@code String} 而非 {@code Map}：列类型是 MySQL 的 {@code JSON}，
     * 但本项目 Boot 4 带的是 <b>Jackson 3</b>（包名 {@code tools.jackson}），
     * 而 MP 的类型处理器按 Jackson 2 编译，直接上 {@code JacksonTypeHandler} 有踩坑风险。
     * 先用 String 把链路跑通，需要时手动解析。
     */
    private String input;

    /** 本次执行的输出结果（JSON），可空 —— 还没跑完时就是 null。 */
    private String output;

    /**
     * 失败原因（长文本），可空且<b>绝不能给默认值</b>。
     *
     * <p>列类型 {@code TEXT}，对应 Java 的 {@code String}。
     */
    private String errorMessage;

    /**
     * 开始执行时间（{@code DATETIME(3)}），可空。
     *
     * <p><b>这里刻意不加 {@code @TableField(fill = ...)}</b>，这是本次评审发现的错误之一：
     * 一旦声明了 {@code fill}，MP 会把该列<b>强制</b>写进 INSERT 语句
     * （源码 {@code TableFieldInfo#getInsertSqlColumnMaybeIf} 中
     * {@code withInsertFill} 直接 return，不套 {@code <if>} 判空），
     * 于是"刚创建、还没开始跑"的记录会被填上当前时间 ——
     * {@code PENDING} 和 {@code RUNNING} 在时间上再也分不清。
     *
     * <p>正确做法：由业务代码在真正开始执行的那一刻手动 {@code setStartedAt(LocalDateTime.now())}。
     */
    private LocalDateTime startedAt;

    /**
     * 执行结束时间（{@code DATETIME(3)}），可空。
     *
     * <p>同上，<b>不能加 {@code fill}</b>：任务还没结束就盖上"结束时间"，语义直接错乱。
     * 由引擎在收尾时手动写入。
     */
    private LocalDateTime finishedAt;

    /**
     * 执行耗时（毫秒），可空。
     *
     * <p><b>字段名必须是 {@code durationMs}</b>（大写 M、小写 s）。
     * MP 的驼峰转下划线规则靠"大写字母"来插入下划线，写成 {@code durationms}
     * 全小写会推出列名 {@code durationms}，与库里的 {@code duration_ms} 对不上，
     * 运行时报 {@code Unknown column 'durationms'}（已实测验证）。
     */
    private Integer durationMs;

    /**
     * 乐观锁版本号，默认 0。
     *
     * <p>与 MP 的 {@code OptimisticLockerInnerInterceptor} 配合使用：
     * 更新时 SQL 会自动带上 {@code WHERE version = 旧值}，并把 {@code version + 1}，
     * 靠影响行数判断有没有并发冲突。需要到时候在 {@code MybatisPlusConfig} 里注册拦截器。
     */
    @Version
    private Integer version;

    /**
     * 全链路追踪 ID（V1.1 新增），可空。
     *
     * <p>一次执行对应一个 traceId，形如 {@code trace-{executionId}-{8位随机}}。
     * 作用：把「HTTP 请求 → 异步线程 → 7 个节点 → 日志/事件/落库」串成一条可追的链。
     * 排查线上问题时，只需 {@code grep <traceId> 日志} 就能还原整条执行故事。
     *
     * <p>为什么落库而不是只放内存：进程重启后，历史执行仍要能按 traceId 反查日志，
     * 单靠内存里的 ThreadLocal 在重启后就丢了。
     *
     * <p>为什么可空：兼容 M1~M7 时期没有 traceId 的历史执行记录。
     */
    private String traceId;

    /**
     * 记录创建时间（{@code DATETIME(3)}），插入时由 MyMetaObjectHandler 填充。
     *
     * <p>这是本表<b>唯一</b>需要自动填充的时间字段 —— 它表示"这条执行记录何时被创建"，
     * 与上面的 {@code startedAt}（何时真正开始跑）是两件事。
     */
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

}
