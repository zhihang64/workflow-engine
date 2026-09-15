package com.workflow.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.workflow.engine.model.entity.WorkflowExecution;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流执行记录表（workflow_executions）的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 后自带单表 CRUD；泛型 {@code WorkflowExecution} 指定操作哪张表。
 *
 * <p><b>关于乐观锁：字段已预留，但当前【尚未启用】</b>。表里的 {@code version} 列
 * （{@code INT NOT NULL DEFAULT 0}）是为并发控制准备的，可现在：
 * <ol>
 *   <li>实体 {@code WorkflowExecution.version} 上<b>还没有</b> {@code @Version} 注解；</li>
 *   <li>{@link com.workflow.engine.config.MybatisPlusConfig} 里<b>还没有</b>注册
 *       {@code OptimisticLockerInnerInterceptor}。</li>
 * </ol>
 * 这两件事必须<b>同时</b>做到，{@code updateById} 才会自动拼出
 * {@code SET version = version + 1 WHERE id = ? AND version = ?}。
 * 只加注解不注册拦截器是<b>静默无效</b>的 —— SQL 里根本不会出现 {@code version} 条件，
 * 并发覆盖照样发生，且不会有任何报错。计划在引擎层实现"改执行状态"时一起启用
 * （设计依据 docs/04-详细设计说明书-LLD.md §2.6）。
 *
 * <p>另外提前记住一条写法约束：{@code update(entity, wrapper)} 这种重载<b>不走</b>乐观锁，
 * 将来改执行状态必须用 {@code updateById}。
 */
@Mapper
public interface WorkflowExecutionMapper extends BaseMapper<WorkflowExecution> {
}
