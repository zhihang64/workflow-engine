package com.workflow.engine.service;

import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.model.enums.NodeStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 乐观锁（{@code @Version}）生效验证 —— M3 并发一致性加固点。
 *
 * <p><b>为什么写这个测试</b>：M2-A 把同层节点改成并行后，多个线程可能同时想更新同一条
 * 执行记录。如果只做「后写覆盖前写」，就会丢更新。{@code OptimisticLockerInnerInterceptor}
 * + 实体 {@code @Version} 的作用是：UPDATE 时带上 {@code version=?} 条件并自增，
 * 版本对不上就影响 0 行、由业务层判冲突。
 *
 * <p><b>怎么验（关键技巧）</b>：不需要真开两个线程去制造竞态。只要模拟「两个快照读到同一个
 * version」：
 * <ol>
 *   <li>插入一行（version=0），selectById 出快照 A；</li>
 *   <li>再 selectById 出快照 B（此时 B.version 也是 0）；</li>
 *   <li>A 先 updateById → 因为 version=0 匹配，影响 1 行，库里 version 变 1；</li>
 *   <li>B 再 updateById（B.version 还是 0）→ 条件 {@code version=0} 不再匹配（库里已是 1），
 *       影响 <b>0</b> 行 —— 这就证明乐观锁生效，后到者被挡下。</li>
 * </ol>
 *
 * <p>{@code @Transactional} 跑完回滚，不脏库。
 */
@SpringBootTest
@Transactional
class OptimisticLockTest {

    @Autowired
    private WorkflowExecutionMapper executionMapper;

    private Long insertFresh() {
        WorkflowExecution exec = new WorkflowExecution();
        exec.setWorkflowId(7777L);
        exec.setStatus(NodeStatus.RUNNING.name());
        exec.setStartedAt(LocalDateTime.now());
        executionMapper.insert(exec);
        return exec.getId();
    }

    @Test
    @DisplayName("两个快照同 version：第一条更新成功(1)，第二条因版本过期影响 0 行")
    void staleVersionUpdateShouldAffectZeroRows() {
        Long id = insertFresh();

        // 快照 A：正常从库里读出来（version=0）
        WorkflowExecution snapshotA = executionMapper.selectById(id);
        assertThat(snapshotA.getVersion()).isZero();

        // 快照 B：模拟「另一个请求在我更新前也读到了同一份数据」。
        // 注意：这里不能再用 selectById(id) 读第二次 —— MyBatis 一级缓存在同一个 SqlSession/事务里
        // 会把第二次相同的查询直接返回同一个对象实例，那样 A、B 就是同一引用，先更新 A 会把 B 的
        // version 也带着变 1，测不出「版本过期」。所以 B 用一份「拷贝了 id 和旧 version」的独立对象，
        // 这正是真实并发下另一个线程手里那份旧快照的样子。
        WorkflowExecution snapshotB = new WorkflowExecution();
        snapshotB.setId(id);
        snapshotB.setVersion(snapshotA.getVersion());   // 仍是 0，故意停留在旧版本

        // 快照 A 先写：应影响 1 行，且把库里的 version 推进到 1
        snapshotA.setErrorMessage("A 写入");
        int rowsA = executionMapper.updateById(snapshotA);
        assertThat(rowsA).isEqualTo(1);

        // 快照 B 用旧 version(0) 再写：库里已是 version=1，条件 version=0 不再匹配 → 影响 0 行
        snapshotB.setErrorMessage("B 写入");
        int rowsB = executionMapper.updateById(snapshotB);
        assertThat(rowsB).isZero();

        // 库里最终是 A 的值，说明 B 的脏写没生效
        WorkflowExecution after = executionMapper.selectById(id);
        assertThat(after.getErrorMessage()).isEqualTo("A 写入");
        assertThat(after.getVersion()).isEqualTo(1);
    }
}
