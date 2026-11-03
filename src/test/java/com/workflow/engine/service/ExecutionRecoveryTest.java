package com.workflow.engine.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ExecutionRecoveryRuner} 启动恢复逻辑的集成测试。
 *
 * <p><b>为什么写这个测试</b>：{@code kill -9} 或断电后，数据库里会残留一批「状态还停在
 * RUNNING / PENDING，但进程早就没了」的僵尸记录。如果不管，用户看到的执行详情永远转圈。
 * M3 的加固方式是「应用启动时扫一遍，把 RUNNING 收敛成 FAILED」，本测试锁住这条清理逻辑
 * 确实把父执行和子节点都改对了。
 *
 * <p><b>为什么 {@code @SpringBootTest} + {@code @Transactional}</b>：
 * <ul>
 *   <li>需要真的经过 MyBatis-Plus 的 UpdateWrapper，才能验证 SQL 条件写对了；</li>
 *   <li>{@code @Transactional} 让测试跑完自动回滚，不留垃圾数据；同时<b>关键</b>：我们
 *       手动 {@code new ExecutionRecoveryRuner(...)} 并调 {@code run()}，而不是让它作为
 *       Bean 在容器启动时自动跑 —— 否则测试上下文一启动就会把库里真实数据全干掉。</li>
 * </ul>
 */
@SpringBootTest
@Transactional
class ExecutionRecoveryTest {

    @Autowired
    private WorkflowExecutionMapper executionMapper;

    @Autowired
    private NodeExecutionMapper nodeExecutionMapper;

    /** 造一条 RUNNING 的父执行，返回它的 id。 */
    private Long insertZombieExecution() {
        WorkflowExecution exec = new WorkflowExecution();
        exec.setWorkflowId(9999L);
        exec.setStatus(NodeStatus.RUNNING.name());
        exec.setStartedAt(LocalDateTime.now());
        executionMapper.insert(exec);
        return exec.getId();
    }

    /** 给某次执行造一个处于指定状态的子节点。 */
    private void insertNodeExecution(Long executionId, String nodeKey, NodeStatus status) {
        NodeExecution ne = new NodeExecution();
        ne.setExecutionId(executionId);
        ne.setNodeId(0L);
        ne.setNodeKey(nodeKey);
        ne.setNodeType(NodeType.LLM.name());
        ne.setStatus(status.name());
        ne.setRetryCount(0);
        nodeExecutionMapper.insert(ne);
    }

    @Test
    @DisplayName("启动恢复：残留的 RUNNING 执行应被收敛为 FAILED，其 PENDING/RUNNING 子节点一并 FAILED")
    void startupRecoveryShouldFailZombieRunningExecutions() throws Exception {
        // 造一条僵尸执行 + 两个子节点（一个 PENDING、一个 RUNNING）
        Long executionId = insertZombieExecution();
        insertNodeExecution(executionId, "llm_1", NodeStatus.PENDING);
        insertNodeExecution(executionId, "llm_2", NodeStatus.RUNNING);

        // 手动实例化并执行恢复器（不进容器自动跑，避免误伤）
        ExecutionRecoveryRuner recoveryRunner =
                new ExecutionRecoveryRuner(executionMapper, nodeExecutionMapper);
        recoveryRunner.run(new DefaultApplicationArguments());

        // 父执行：变 FAILED，错误信息含「进程重启」，finishedAt 已写
        WorkflowExecution exec = executionMapper.selectById(executionId);
        assertThat(exec.getStatus()).isEqualTo(NodeStatus.FAILED.name());
        assertThat(exec.getErrorMessage()).contains("进程重启");
        assertThat(exec.getFinishedAt()).isNotNull();

        // 子节点：两个都变 FAILED
        List<NodeExecution> nodes = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId));
        assertThat(nodes).hasSize(2);
        assertThat(nodes).allSatisfy(n ->
                assertThat(n.getStatus()).isEqualTo(NodeStatus.FAILED.name()));
    }

    @Test
    @DisplayName("启动恢复：已经终态（SUCCESS）的执行不受影响——不误伤")
    void recoveryShouldNotTouchFinishedExecutions() throws Exception {
        // 造一条已是 SUCCESS 的执行
        WorkflowExecution exec = new WorkflowExecution();
        exec.setWorkflowId(8888L);
        exec.setStatus(NodeStatus.SUCCESS.name());
        exec.setStartedAt(LocalDateTime.now());
        exec.setFinishedAt(LocalDateTime.now());
        executionMapper.insert(exec);
        Long finishedId = exec.getId();

        new ExecutionRecoveryRuner(executionMapper, nodeExecutionMapper)
                .run(new DefaultApplicationArguments());

        // 依然是 SUCCESS，没被误改成 FAILED
        WorkflowExecution after = executionMapper.selectById(finishedId);
        assertThat(after.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());
    }
}
