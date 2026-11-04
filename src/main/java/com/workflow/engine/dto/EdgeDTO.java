package com.workflow.engine.dto;

/**
 * 连线传输对象（请求入参 / 详情出参共用）。
 *
 * <p>两端都用 nodeKey 表达（同 NodeDTO 的理由），服务层入库时翻成节点 id。
 *
 * @param sourceNodeKey 起始节点 nodeKey
 * @param targetNodeKey 目标节点 nodeKey
 * @param sourcePort    起始节点端口；普通节点为 null，CONDITION 节点为 "true" / "false"
 */
public record EdgeDTO(
        String sourceNodeKey,
        String targetNodeKey,
        String sourcePort
) {
}
