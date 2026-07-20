package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.workflow.engine.mapper.WorkflowDefinitionMapper;
import com.workflow.engine.mapper.WorkflowEdgeMapper;
import com.workflow.engine.mapper.WorkflowNodeMapper;
import com.workflow.engine.model.dto.CreateWorkflowRequest;
import com.workflow.engine.model.entity.WorkflowDefinition;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.vo.WorkflowDetailVO;
import com.workflow.engine.service.WorkflowDefinitionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class WorkflowDefinitionServiceImpl implements WorkflowDefinitionService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowEdgeMapper edgeMapper;

    public WorkflowDefinitionServiceImpl(WorkflowDefinitionMapper definitionMapper,
                                         WorkflowNodeMapper nodeMapper,
                                         WorkflowEdgeMapper edgeMapper) {
        this.definitionMapper = definitionMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
    }

    /**
     * 创建工作流：先存定义，再批量存节点，最后存连线
     * 用 @Transactional 保证原子性——要么全成功，要么全回滚
     */
    @Override
    @Transactional
    public Long createWorkflow(CreateWorkflowRequest request) {
        // 1. 保存工作流定义
        WorkflowDefinition definition = new WorkflowDefinition();
        definition.setName(request.getName());
        definition.setDescription(request.getDescription());
        definition.setStatus("DRAFT");
        definition.setVersion(1);
        definitionMapper.insert(definition);

        Long workflowId = definition.getId();

        // 2. 批量保存节点，同时建立 nodeKey -> nodeId 的映射（连线需要用）
        Map<String, Long> nodeKeyToId = new HashMap<>();
        for (CreateWorkflowRequest.NodeDTO nodeDTO : request.getNodes()) {
            WorkflowNode node = new WorkflowNode();
            node.setWorkflowId(workflowId);
            node.setNodeKey(nodeDTO.getNodeKey());
            node.setName(nodeDTO.getName());
            node.setNodeType(nodeDTO.getNodeType());
            node.setConfig(nodeDTO.getConfig());
            node.setPositionX(nodeDTO.getPositionX() != null ? nodeDTO.getPositionX() : 0);
            node.setPositionY(nodeDTO.getPositionY() != null ? nodeDTO.getPositionY() : 0);
            nodeMapper.insert(node);
            nodeKeyToId.put(nodeDTO.getNodeKey(), node.getId());
        }

        // 3. 保存连线，用 nodeKeyToId 映射把 nodeKey 转成真正的 nodeId
        if (request.getEdges() != null) {
            for (CreateWorkflowRequest.EdgeDTO edgeDTO : request.getEdges()) {
                WorkflowEdge edge = new WorkflowEdge();
                edge.setWorkflowId(workflowId);
                edge.setSourceNodeId(nodeKeyToId.get(edgeDTO.getSourceNodeKey()));
                edge.setTargetNodeId(nodeKeyToId.get(edgeDTO.getTargetNodeKey()));
                edge.setSourcePort(edgeDTO.getSourcePort());
                edgeMapper.insert(edge);
            }
        }

        return workflowId;
    }

    /**
     * 查询工作流详情：先查定义，再查节点和连线，组装成 VO
     */
    @Override
    public WorkflowDetailVO getWorkflowDetail(Long workflowId) {
        // 查定义
        WorkflowDefinition definition = definitionMapper.selectById(workflowId);
        if (definition == null) {
            throw new IllegalArgumentException("工作流不存在: " + workflowId);
        }

        return buildDetailVO(definition);
    }

    @Override
    public List<WorkflowDetailVO> listWorkflows() {
        List<WorkflowDefinition> definitions = definitionMapper.selectList(null);
        return definitions.stream().map(this::buildDetailVO).collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void updateStatus(Long workflowId, String status) {
        WorkflowDefinition definition = definitionMapper.selectById(workflowId);
        if (definition == null) {
            throw new IllegalArgumentException("工作流不存在: " + workflowId);
        }
        definition.setStatus(status);
        definitionMapper.updateById(definition);
    }

    @Override
    @Transactional
    public void deleteWorkflow(Long workflowId) {
        // 外键设置了 ON DELETE CASCADE，删定义会自动删节点和连线
        definitionMapper.deleteById(workflowId);
    }

    /**
     * 把实体组装成 VO（包含节点和连线）
     */
    private WorkflowDetailVO buildDetailVO(WorkflowDefinition definition) {
        WorkflowDetailVO vo = new WorkflowDetailVO();
        vo.setId(definition.getId());
        vo.setName(definition.getName());
        vo.setDescription(definition.getDescription());
        vo.setStatus(definition.getStatus());
        vo.setVersion(definition.getVersion());
        vo.setCreatedAt(definition.getCreatedAt());
        vo.setUpdatedAt(definition.getUpdatedAt());

        // 查节点
        List<WorkflowNode> nodes = nodeMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<WorkflowNode>()
                        .eq(WorkflowNode::getWorkflowId, definition.getId())
        );

        // 建立 id -> nodeKey 映射（连线 VO 需要用 nodeKey 而不是 id）
        Map<Long, String> nodeIdToKey = new HashMap<>();
        List<WorkflowDetailVO.NodeVO> nodeVOs = nodes.stream().map(n -> {
            WorkflowDetailVO.NodeVO nvo = new WorkflowDetailVO.NodeVO();
            nvo.setId(n.getId());
            nvo.setNodeKey(n.getNodeKey());
            nvo.setName(n.getName());
            nvo.setNodeType(n.getNodeType());
            nvo.setConfig(n.getConfig());
            nvo.setPositionX(n.getPositionX());
            nvo.setPositionY(n.getPositionY());
            nodeIdToKey.put(n.getId(), n.getNodeKey());
            return nvo;
        }).collect(Collectors.toList());
        vo.setNodes(nodeVOs);

        // 查连线
        List<WorkflowEdge> edges = edgeMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<WorkflowEdge>()
                        .eq(WorkflowEdge::getWorkflowId, definition.getId())
        );

        List<WorkflowDetailVO.EdgeVO> edgeVOs = edges.stream().map(e -> {
            WorkflowDetailVO.EdgeVO evo = new WorkflowDetailVO.EdgeVO();
            evo.setId(e.getId());
            evo.setSourceNodeKey(nodeIdToKey.get(e.getSourceNodeId()));
            evo.setTargetNodeKey(nodeIdToKey.get(e.getTargetNodeId()));
            evo.setSourcePort(e.getSourcePort());
            return evo;
        }).collect(Collectors.toList());
        vo.setEdges(edgeVOs);

        return vo;
    }
    @Override
    @Transactional
    public void updateName(Long id, String name) {
        LambdaUpdateWrapper<WorkflowDefinition> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(WorkflowDefinition::getId, id)        // WHERE id = ?
                .set(WorkflowDefinition::getName, name);   // SET name = ?
        definitionMapper.update(null, wrapper);                  // 执行更新
    }

}
