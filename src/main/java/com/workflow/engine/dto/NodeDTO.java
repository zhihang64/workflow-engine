package com.workflow.engine.dto;

/**
 * 节点传输对象（请求入参 / 详情出参共用）。
 *
 * <p>为什么用 nodeKey 而不是数据库 id：nodeKey（如 "node_1"）是业务键，前端画布、LLM 提示词
 * 里的 {{node_1}} 引用、连线两端都用它；自增 id 是实现细节，不该泄露到接口上。服务层负责
 * nodeKey ↔ id 的双向翻译。
 *
 * @param nodeKey   节点业务键，工作流内唯一
 * @param name      节点显示名
 * @param nodeType  节点类型：START / END / LLM / HTTP / CONDITION
 * @param config    节点配置（JSON 字符串，如 LLM 的 model/promptTemplate）
 * @param positionX 画布 X 坐标（可为 null）
 * @param positionY 画布 Y 坐标（可为 null）
 */
public record NodeDTO(
        String nodeKey,
        String name,
        String nodeType,
        String config,
        Integer positionX,
        Integer positionY
) {
}
