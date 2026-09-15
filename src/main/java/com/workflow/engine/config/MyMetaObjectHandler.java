package com.workflow.engine.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * MyBatis-Plus 字段自动填充处理器。
 *
 * <p><b>它解决什么问题</b>：{@code created_at} / {@code updated_at} 这两个"记录本身的时间戳"，
 * 每次 INSERT / UPDATE 都要手写 {@code entity.setCreatedAt(LocalDateTime.now())}，
 * 忘了写就是空值。这个类让 MP 在生成 SQL 前自动替你把值填进实体对象，业务代码里完全不用管。
 *
 * <p><b>它和数据库默认值的关系</b>：库里的列定义是
 * {@code NOT NULL DEFAULT CURRENT_TIMESTAMP(3)}，看似能兜底，其实兜不住 ——
 * 因为 MP 对挂了 {@code fill} 的字段会把它<b>强制写进 INSERT 列清单</b>
 * （源码 {@code TableFieldInfo#getInsertSqlColumnMaybeIf()}：{@code if (withInsertFill) return sqlScript;}，
 * 不套 {@code <if>} 判空），于是 SQL 变成
 * {@code INSERT INTO workflow_definitions (..., created_at) VALUES (..., NULL)}。
 * <b>列被显式赋成 NULL，数据库的 DEFAULT 就永远不会生效了</b>，直接报
 * {@code ERROR 1048: Column 'created_at' cannot be null}。
 * 所以这个 Handler <b>不是可选项</b>：挂了 fill 就必须有 Handler，否则一插入就报错。
 *
 * <p><b>{@code @Component} 为什么不能省</b>：MP 是通过
 * {@code getBeanThen(MetaObjectHandler.class, globalConfig::setMetaObjectHandler)}
 * 从 <b>Spring 容器里按类型找</b>这个 Bean 的。没有 {@code @Component}，
 * 这个类只是个"普通类"，容器里根本没有它的实例 → {@code globalConfig.metaObjectHandler} 为 null
 * → 填充逻辑静默不执行 → 又回到上面那个 1048 报错。
 * <b>而且它不会报"找不到 Handler"，只会报数据库列不能为 null</b>，是那种让人查错方向的坑。
 *
 * <p><b>为什么 insert 用 strict 而 update 不用</b>（MP 3.5.17 源码实测结论）：
 * <ul>
 *   <li>{@code strictInsertFill} → 走 {@code strictFillStrategy}，
 *       语义是"<b>原值非 null 就不覆盖</b>"。INSERT 时新对象的时间字段本来是 null，会被填上；
 *       而如果你手动设了值（比如做数据迁移要保留原始时间），strict 会尊重你的赋值。<b>这正是想要的。</b></li>
 *   <li>{@code strictUpdateFill} → <b>同样有"有值不覆盖"的语义，用在 UPDATE 上就错了</b>：
 *       从库里查出来的对象 {@code updatedAt} 带着旧值 → strict 判定"非 null" → 跳过不填 →
 *       但 {@code updated_at} 因为挂了 fill 会<b>强制进 SET 子句</b>
 *       （源码 {@code TableFieldInfo#getSqlSet()}：{@code if (withUpdateFill) return sqlSet;}，
 *       同样不套 {@code <if>}）→ 于是把<b>旧值又写回去</b>。
 *       更糟的是 MySQL 的 {@code ON UPDATE CURRENT_TIMESTAMP(3)} 只在"列未被显式赋值"时才触发，
 *       这里显式写了旧值 → 数据库那层兜底也失效 → <b>{@code updated_at} 永久冻结在插入时刻</b>。</li>
 *   <li>所以 UPDATE 必须用 {@code setFieldValByName} —— 它的实现是
 *       {@code if (Objects.nonNull(fieldVal) && metaObject.hasSetter(fieldName))}，
 *       <b>只判"新值是否为 null"和"实体有没有这个 setter"，不判原值</b>，因此会强制刷新。
 *       顺带一提：{@code WorkflowEdge} / {@code WorkflowExecution} / {@code NodeExecution}
 *       三张表没有 {@code updated_at} 列，实体里也没有 {@code updatedAt} 字段，
 *       {@code hasSetter("updatedAt")} 返回 false → 自动跳过，<b>不会报错</b>，一套 Handler 通吃 5 张表。</li>
 * </ul>
 *
 * @see com.workflow.engine.model.entity.WorkflowDefinition#getCreatedAt()
 */
@Component
public class MyMetaObjectHandler implements MetaObjectHandler {

    /**
     * INSERT 前自动填充。
     *
     * <p>插入时把 {@code createdAt} 和 {@code updatedAt} 都设成当前时间 ——
     * 一条记录刚创建时，"创建时间"和"最后修改时间"本来就是同一时刻。
     *
     * <p>用 {@code strictInsertFill} 而不是 {@code setFieldValByName}：<b>尊重调用方已设的值</b>。
     * 创建新对象时两个字段都是 null 会被填充；如果业务代码手动设了（数据迁移场景），则保持不动。
     *
     * <p>注意这里只处理"创建记录时就能确定"的时间。{@code started_at} / {@code finished_at}
     * 属于"业务动作发生时"才确定的时间，<b>刻意不在这里填</b> ——
     * 否则执行记录一创建（还是 PENDING 状态）就写上了开始和结束时间，语义就乱了。
     *
     * @param metaObject 被插入实体的反射包装对象，{@code setValue} 会直接改到实体字段上
     */
    @Override
    public void insertFill(MetaObject metaObject) {
        // 取一次 now，保证两个字段的时间完全一致（分两次取可能差几毫秒）
        LocalDateTime now = LocalDateTime.now();
        this.strictInsertFill(metaObject, "createdAt", LocalDateTime.class, now);
        this.strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, now);
    }

    /**
     * UPDATE 前自动刷新 {@code updatedAt}。
     *
     * <p><b>这里必须用 {@code setFieldValByName} 而不是 {@code strictUpdateFill}</b>，原因见类注释：
     * strict 系列"有值不覆盖"，而到 UPDATE 这一步实体上的 {@code updatedAt}
     * 已经从库里带出了旧值，用 strict 就会把旧值原样写回去，导致时间永远不更新。
     *
     * <p>换个角度理解：这个方法唯一的意义就是"刷新时间"，
     * 所以它必须无条件覆盖 —— 判 null 反而是反逻辑的。
     *
     * @param metaObject 被更新实体的反射包装对象
     */
    @Override
    public void updateFill(MetaObject metaObject) {
        this.setFieldValByName("updatedAt", LocalDateTime.now(), metaObject);
    }
}
