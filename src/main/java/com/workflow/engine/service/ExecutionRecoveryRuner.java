package com.workflow.engine.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowExecution;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 启动崩溃恢复：把上一个进程遗留的 RUNNING 执行收敛为 FAILED。
 *
 * <p>为什么用 {@link ApplicationRunner}：容器已就绪、业务尚未开跑，此刻数据库里还处于
 * RUNNING 的执行一定是上次进程被 kill 后遗留的「僵尸」，不可能有线程还在推进它。
 * 用 {@code @PostConstruct} 时机太早（Mapper 未必就绪）。
 *
 * <p>收敛范围：父执行 {@code workflow_executions} 与其下 PENDING/RUNNING 的子节点
 * {@code node_executions} 一并标 FAILED，避免父子状态不一致。
 */
@Slf4j
@Component
public class ExecutionRecoveryRuner implements ApplicationRunner {

    private final WorkflowExecutionMapper executionMapper;
    private final NodeExecutionMapper nodeExecutionMapper;

    public ExecutionRecoveryRuner(WorkflowExecutionMapper executionMapper,
                                  NodeExecutionMapper nodeExecutionMapper) {
        this.executionMapper = executionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 1. 扫出所有遗留的 RUNNING 执行
        List<WorkflowExecution> zombies = executionMapper.selectList(
                new QueryWrapper<WorkflowExecution>().eq("status", "RUNNING")
        );
        if (zombies.isEmpty()) {
            log.info("启动恢复检查：没有残留的 RUNNING 执行，跳过");
            return;
        }
        log.warn("启动恢复检查：发现 {} 个残留 RUNNING 执行，开始收敛为 FAILED", zombies.size());

        for (WorkflowExecution z : zombies) {
            Long execId = z.getId();
            String reason = "进程重启，执行中断（" + LocalDateTime.now() + " 启动时收敛）";

            // 2. 父执行：再加一道 status=RUNNING 条件，避免与其他操作打架
            executionMapper.update(null, new UpdateWrapper<WorkflowExecution>()
                    .eq("id", execId)
                    .eq("status", "RUNNING")
                    .set("status", "FAILED")
                    .set("error_message", reason)
                    .set("finished_at", LocalDateTime.now()));

            // 3. 子节点：未完成的 PENDING/RUNNING 一并标 FAILED
            nodeExecutionMapper.update(null, new UpdateWrapper<NodeExecution>()
                    .eq("execution_id", execId)
                    .in("status", "PENDING", "RUNNING")
                    .set("status", "FAILED")
                    .set("error_message", reason)
                    .set("finished_at", LocalDateTime.now()));
        }
        log.warn("启动恢复检查：{} 个僵尸执行已收敛为 FAILED", zombies.size());
    }
}
