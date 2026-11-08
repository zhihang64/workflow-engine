package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.EdgeDTO;
import com.workflow.engine.dto.NodeDTO;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.engine.TopologicalSorter;
import com.workflow.engine.mapper.WorkflowDefinitionMapper;
import com.workflow.engine.mapper.WorkflowEdgeMapper;
import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.mapper.WorkflowNodeMapper;
import com.workflow.engine.model.entity.WorkflowDefinition;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.service.WorkflowService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流定义管理服务实现：定义的增删改查 + 节点/连线的装配 + 发布前 DAG 校验。
 *
 * <p>与执行侧的分工：这里只碰「定义」（workflow_definitions / workflow_nodes / workflow_edges 三表），
 * 不掺执行（workflow_executions / node_executions）；执行由 ExecutionServiceImpl 负责。
 *
 * <p>关键约定：
 * <ul>
 *   <li>对外用 nodeKey（业务键，如 "node_1"）表达节点，入库要翻译成自增 id；</li>
 *   <li>创建是 @Transactional 的：定义 + N 个节点 + N 条连线要么全成、要么全回滚；</li>
 *   <li>发布（PUBLISHED）前必须校验 DAG 无环——复用 TopologicalSorter，有环抛 CyclicGraphException；</li>
 *   <li>删除前要检查是否已有执行记录，有则拒绝（409），建议改为归档。</li>
 * </ul>
 */
@Service
public class WorkflowServiceImpl implements WorkflowService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowEdgeMapper edgeMapper;
    private final WorkflowExecutionMapper executionMapper;

    public WorkflowServiceImpl(WorkflowDefinitionMapper definitionMapper,
                               WorkflowNodeMapper nodeMapper,
                               WorkflowEdgeMapper edgeMapper,
                               WorkflowExecutionMapper executionMapper) {
        this.definitionMapper = definitionMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.executionMapper = executionMapper;
    }

    /**
     * 创建工作流：插入定义 → 逐个插节点（同时建 nodeKey→id 映射）→ 按 nodeKey 翻译出 id 后插连线。
     *
     * <p>事务性：任何一步抛异常，整笔回滚，不会留下「只有定义没有节点」的半成品。
     *
     * @return 新工作流 id
     */
    @Override
    @Transactional
    public Long create(CreateWorkflowRequest request) {
        // 1) 定义
        WorkflowDefinition def = new WorkflowDefinition();
        def.setName(request.name());
        def.setDescription(request.description());
        def.setStatus("DRAFT");
        def.setVersion(0);
        definitionMapper.insert(def);
        Long workflowId = def.getId();

        // 2) 节点：insert 后 MyBatis-Plus 会回填自增 id，用 nodeKey→id 建映射供连线翻译
        Map<String, Long> keyToId = new HashMap<>();
        for (NodeDTO n : request.nodes()) {
            WorkflowNode node = new WorkflowNode();
            node.setWorkflowId(workflowId);
            node.setNodeKey(n.nodeKey());
            node.setName(n.name());
            node.setNodeType(n.nodeType());
            node.setConfig(n.config());
            node.setPositionX(n.positionX());
            node.setPositionY(n.positionY());
            nodeMapper.insert(node);
            if (keyToId.put(n.nodeKey(), node.getId()) != null) {
                // put 返回旧值非 null 说明 nodeKey 重复
                throw new IllegalArgumentException("节点 nodeKey 重复:" + n.nodeKey());
            }
        }

        // 3) 连线：把两端的 nodeKey 翻成节点 id；翻译不到说明引用了不存在的节点
        if (request.edges() != null) {
            for (EdgeDTO e : request.edges()) {
                Long srcId = keyToId.get(e.sourceNodeKey());
                Long tgtId = keyToId.get(e.targetNodeKey());
                if (srcId == null || tgtId == null) {
                    throw new IllegalArgumentException(
                            "连线引用了不存在的节点：" + e.sourceNodeKey() + "->" + e.targetNodeKey());
                }
                WorkflowEdge edge = new WorkflowEdge();
                edge.setWorkflowId(workflowId);
                edge.setSourceNodeId(srcId);
                edge.setTargetNodeId(tgtId);
                edge.setSourcePort(e.sourcePort());
                edgeMapper.insert(edge);
            }
        }

        return workflowId;
    }

    /** 全量列表（定义本身，不含节点/连线明细）。 */
    @Override
    public List<WorkflowDefinition> list() {
        return definitionMapper.selectList(null);
    }

    /**
     * 详情：定义 + 节点 + 连线。连线里的 sourceNodeId/targetNodeId 要反译回 nodeKey 再返回，
     * 前端/调用方只认 nodeKey，不认数据库自增 id。
     *
     * @return 不存在时返回 null（由 Controller 转成 404）
     */
    @Override
    public WorkflowDetailVO detail(Long id) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            return null;
        }

        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery()
                        .eq(WorkflowNode::getWorkflowId, id)
                        .orderByAsc(WorkflowNode::getId));

        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery()
                        .eq(WorkflowEdge::getWorkflowId, id));

        // id→nodeKey 反译表
        Map<Long, String> idToKey = new HashMap<>();
        for (WorkflowNode n : nodes) {
            idToKey.put(n.getId(), n.getNodeKey());
        }

        List<NodeDTO> nodeDTOS = new ArrayList<>();
        for (WorkflowNode n : nodes) {
            nodeDTOS.add(new NodeDTO(n.getNodeKey(), n.getName(), n.getNodeType(),
                    n.getConfig(), n.getPositionX(), n.getPositionY()));
        }
        List<EdgeDTO> edgeDTOS = new ArrayList<>();
        for (WorkflowEdge e : edges) {
            edgeDTOS.add(new EdgeDTO(
                    idToKey.get(e.getSourceNodeId()),
                    idToKey.get(e.getTargetNodeId()),
                    e.getSourcePort()));
        }

        return new WorkflowDetailVO(def, nodeDTOS, edgeDTOS);
    }

    /**
     * 变更状态（发布 / 归档）。发布到 PUBLISHED 前必须做 DAG 校验（有环不能发）。
     */
    @Override
    public void updateStatus(Long id, String targetStatus) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new WorkflowNotFoundException("工作流不存在：id = " + id);
        }
        if ("PUBLISHED".equals(targetStatus)) {
            validateDag(id);
        }
        def.setStatus(targetStatus);
        definitionMapper.updateById(def);
    }

    /**
     * DAG 校验：取该工作流的全部节点 + 连线，交给 TopologicalSorter 做拓扑排序。
     * 有环会抛 CyclicGraphException（→ 400 / 1002），边引用不存在的节点抛 IllegalArgumentException。
     */
    private void validateDag(Long workflowId) {
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法发布");
        }
        Map<Long, String> idToKey = new HashMap<>();
        List<String> nodeKeys = new ArrayList<>();
        for (WorkflowNode n : nodes) {
            idToKey.put(n.getId(), n.getNodeKey());
            nodeKeys.add(n.getNodeKey());
        }
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, workflowId));
        List<String[]> edgePairs = new ArrayList<>();
        for (WorkflowEdge e : edges) {
            edgePairs.add(new String[]{idToKey.get(e.getSourceNodeId()), idToKey.get(e.getTargetNodeId())});
        }
        TopologicalSorter.sort(nodeKeys, edgePairs);
    }

    /** 改名。 */
    @Override
    public void updateName(Long id, String newName) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new WorkflowNotFoundException("工作流不存在：id=" + id);
        }
        def.setName(newName);
        definitionMapper.updateById(def);
    }

    /**
     * 删除：先查是否已有执行记录，有则拒绝（409，提示改归档）；
     * 无则按 连线 → 节点 → 定义 的顺序删（外键依赖从叶子往根删）。
     */
    @Override
    @Transactional
    public void delete(Long id) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new WorkflowNotFoundException("工作流不存在：id=" + id);
        }

        // 注意：按 workflowId 查执行记录（之前写成按执行表主键 id 查，永远是 0，判重失效）
        Long exeCount = executionMapper.selectCount(
                Wrappers.<WorkflowExecution>lambdaQuery().eq(WorkflowExecution::getWorkflowId, id));
        if (exeCount != null && exeCount > 0) {
            throw new IllegalStateException("该工作流已有" + exeCount + "条执行记录，不能删除（请改为归档）");
        }

        edgeMapper.delete(Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, id));
        nodeMapper.delete(Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, id));
        definitionMapper.deleteById(id);
    }
}
