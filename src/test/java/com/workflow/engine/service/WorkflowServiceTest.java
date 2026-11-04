package com.workflow.engine.service;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.EdgeDTO;
import com.workflow.engine.dto.NodeDTO;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.engine.CyclicGraphException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WorkflowService} 集成测试：定义 CRUD 全链路 + 发布前 DAG 校验。
 *
 * <p>为什么用 {@code @SpringBootTest + @Transactional}：
 * 需要真实的 MyBatis-Plus + MySQL 才能验证「三表同生共死」「nodeKey↔id 翻译」「拓扑排序校验」这些
 * 只有落库才知道对不对的事；而每个用例跑完自动回滚，不污染库、也不必手写清理。
 *
 * <p>与 {@code ExecutionServiceIntegrationTest} 的区别（很重要）：那边因为 {@code startExecution}
 * 是异步的（另起线程、看不到未提交事务），必须去掉 @Transactional 改成手动清理 + 轮询终态；
 * 本类都是同步调用，没有跨线程，@Transactional 回滚完全安全。
 */
@SpringBootTest
@Transactional
class WorkflowServiceTest {

    @Autowired
    private WorkflowService workflowService;

    /**
     * 造一张 START → LLM → END 的直线图请求。
     *
     * <p>注意 config 一栏必须本身是合法 JSON（workflow_nodes.config 是 MySQL JSON 列）：
     * LLM 用对象字面量，END 用带转义的字符串字面量 {@code "\"{{llm_1}}\""}。
     * 名字带 nanoTime 保证多次运行不撞唯一约束。
     */
    private CreateWorkflowRequest straightLine() {
        return new CreateWorkflowRequest(
                "测试图-" + System.nanoTime(),
                "单测",
                List.of(
                        new NodeDTO("start", "开始", "START", null, 0, 0),
                        new NodeDTO("llm_1", "总结", "LLM",
                                "{\"model\":\"deepseek-chat\",\"promptTemplate\":\"总结：{{start}}\"}", 100, 0),
                        new NodeDTO("end", "结束", "END", "\"{{llm_1}}\"", 200, 0)),
                List.of(
                        new EdgeDTO("start", "llm_1", null),
                        new EdgeDTO("llm_1", "end", null)));
    }

    @Test
    @DisplayName("创建后详情能查回节点与连线（nodeKey 粒度对称）")
    void createThenDetailRoundTrip() {
        Long id = workflowService.create(straightLine());

        WorkflowDetailVO detail = workflowService.detail(id);

        assertThat(detail).isNotNull();
        assertThat(detail.definition().getName()).startsWith("测试图-");
        // 新建默认 DRAFT，没走发布
        assertThat(detail.definition().getStatus()).isEqualTo("DRAFT");
        // 3 个节点、2 条连线都要能查回来
        assertThat(detail.nodes()).hasSize(3);
        assertThat(detail.nodes()).extracting(NodeDTO::nodeKey)
                .containsExactlyInAnyOrder("start", "llm_1", "end");
        assertThat(detail.edges()).hasSize(2);
        // 连线的两端应该是 nodeKey（不是数据库自增 id）——验证 id→key 反译正确
        assertThat(detail.edges()).allSatisfy(e -> {
            assertThat(e.sourceNodeKey()).isIn("start", "llm_1", "end");
            assertThat(e.targetNodeKey()).isIn("start", "llm_1", "end");
        });
    }

    @Test
    @DisplayName("发布合法直线图应成功")
    void publishValidGraph() {
        Long id = workflowService.create(straightLine());

        // 发布前会跑 validateDag → TopologicalSorter；直线无环，应通过
        workflowService.updateStatus(id, "PUBLISHED");

        assertThat(workflowService.detail(id).definition().getStatus()).isEqualTo("PUBLISHED");
    }

    @Test
    @DisplayName("发布有环图应抛 CyclicGraphException")
    void publishCyclicGraphShouldFail() {
        // A → B → A 构成环，拓扑排序必然抛
        CreateWorkflowRequest cyclic = new CreateWorkflowRequest(
                "有环图-" + System.nanoTime(), null,
                List.of(new NodeDTO("A", "A", "LLM", "{}", 0, 0),
                        new NodeDTO("B", "B", "LLM", "{}", 0, 0)),
                List.of(new EdgeDTO("A", "B", null),
                        new EdgeDTO("B", "A", null)));
        Long id = workflowService.create(cyclic);

        assertThatThrownBy(() -> workflowService.updateStatus(id, "PUBLISHED"))
                .isInstanceOf(CyclicGraphException.class);
    }

    @Test
    @DisplayName("改名生效")
    void updateName() {
        Long id = workflowService.create(straightLine());

        workflowService.updateName(id, "新名字");

        assertThat(workflowService.detail(id).definition().getName()).isEqualTo("新名字");
    }

    @Test
    @DisplayName("删除后详情为空")
    void deleteThenDetailNull() {
        Long id = workflowService.create(straightLine());

        // 该工作流尚无执行记录，应能删掉（连带 nodes/edges 一起删）
        workflowService.delete(id);

        assertThat(workflowService.detail(id)).isNull();
    }
}
