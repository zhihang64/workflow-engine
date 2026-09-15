package com.workflow.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.workflow.engine.model.entity.WorkflowEdge;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流连线表（workflow_edges）的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 后自带单表 CRUD；泛型 {@code WorkflowEdge} 指定操作哪张表。
 * 引擎做拓扑排序时需要把某个工作流的全部边一次读出来算入度，
 * 对应的就是 {@code selectList(条件: workflow_id = ?)}。
 *
 * <p>打 {@code @Mapper} 让 MyBatis 生成动态代理实现并注册成 Bean（接口本身无法 new）。
 */
@Mapper
public interface WorkflowEdgeMapper extends BaseMapper<WorkflowEdge> {
}
