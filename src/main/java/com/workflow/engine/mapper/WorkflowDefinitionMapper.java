package com.workflow.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.workflow.engine.model.entity.WorkflowDefinition;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流定义表（workflow_definitions）的数据访问接口。
 *
 * <p><b>继承 BaseMapper 拿到了什么</b>：不用写一行 XML / SQL，就自带 17 个通用单表方法 ——
 * {@code insert}、{@code deleteById}、{@code updateById}、{@code selectById}、
 * {@code selectList}、{@code selectPage}、{@code selectCount} 等。
 * 泛型实参 {@code WorkflowDefinition} 有两层作用：
 * <ol>
 *   <li>告诉 MyBatis-Plus 这个 Mapper 操作哪张表（表名来自实体的 {@code @TableName}）</li>
 *   <li>方法签名里的返回类型跟着确定，例如 {@code selectById} 返回 {@code WorkflowDefinition}</li>
 * </ol>
 *
 * <p><b>@Mapper 为什么必须有</b>：Mapper 是接口，接口不能 new。MyBatis 在启动时扫描到
 * 打了 {@code @Mapper} 的接口，会用 JDK 动态代理生成一个实现类并注册成 Bean，
 * Service 层注入的其实是这个代理对象 —— 所有 SQL 都由代理在运行时拼装执行。
 *
 * <p><b>为什么逐个打 @Mapper 而不是在启动类上打 @MapperScan</b>：项目里所有 Mapper 都在
 * {@code com.workflow.engine.mapper} 这一个包，逐个标注声明更明确、也不依赖包扫描路径的隐式约定；
 * 将来若要加自定义 SQL，同样在这个接口里加方法即可（复杂查询写在 {@code resources/mapper/*.xml}）。
 */
@Mapper
public interface WorkflowDefinitionMapper extends BaseMapper<WorkflowDefinition> {
}
