package com.workflow.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.workflow.engine.model.entity.NodeExecution;
import org.apache.ibatis.annotations.Mapper;

/**
 * 节点执行明细表（node_executions）的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 后自带单表 CRUD；泛型 {@code NodeExecution} 指定操作哪张表。
 *
 * <p>这张表是"每个方块跑一次记一笔"的流水表，写入频繁、只增不改。
 * 引擎查某次执行的全过程时按 {@code execution_id} 过滤，对应 {@code KEY idx_execution_id}。
 */
@Mapper
public interface NodeExecutionMapper extends BaseMapper<NodeExecution> {
}
