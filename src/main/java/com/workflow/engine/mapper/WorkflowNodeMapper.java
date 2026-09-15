package com.workflow.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.workflow.engine.model.entity.WorkflowNode;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流节点表（workflow_nodes）的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 后自带单表 CRUD；泛型 {@code WorkflowNode} 指定操作哪张表。
 * 后续引擎加载 DAG 时会用 {@code selectList(条件: workflow_id = ?)} 一次取回某个工作流的全部节点。
 *
 * <p>打 {@code @Mapper} 让 MyBatis 生成动态代理实现并注册成 Bean（接口本身无法 new）。
 */
@Mapper
public interface WorkflowNodeMapper extends BaseMapper<WorkflowNode> {
}
