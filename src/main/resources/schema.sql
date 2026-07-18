-- ============================================================
-- AI Agent 工作流引擎 - 数据库初始化脚本
-- 数据库: workflow_engine
-- ============================================================

-- 使用数据库
USE workflow_engine;

-- ============================================================
-- 1. 工作流定义表
-- 一个工作流 = 一个有向无环图(DAG)，包含多个节点和连线
-- ============================================================
CREATE TABLE IF NOT EXISTS workflow_definitions (
    id              BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    name            VARCHAR(100)    NOT NULL                 COMMENT '工作流名称',
    description     VARCHAR(500)    DEFAULT NULL             COMMENT '工作流描述',
    status          VARCHAR(20)     NOT NULL DEFAULT 'DRAFT' COMMENT '状态: DRAFT/ACTIVE/ARCHIVED',
    version         INT             NOT NULL DEFAULT 1       COMMENT '版本号，每次修改+1',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP                          COMMENT '创建时间',
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流定义表';


-- ============================================================
-- 2. 工作流节点表
-- 每个节点是图中一个"积木块"，有类型和配置
-- node_type:
--   START     - 起始节点，接收用户输入
--   LLM       - 调用大模型(DeepSeek等)
--   HTTP      - 发送HTTP请求
--   CONDITION - 条件判断，产生分支
--   END       - 结束节点，输出最终结果
-- config 存JSON，不同节点类型有不同的配置结构
-- ============================================================
CREATE TABLE IF NOT EXISTS workflow_nodes (
    id              BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    workflow_id     BIGINT          NOT NULL                 COMMENT '所属工作流ID',
    node_key        VARCHAR(50)     NOT NULL                 COMMENT '节点标识(工作流内唯一，如 node_1)',
    name            VARCHAR(100)    NOT NULL                 COMMENT '节点显示名称',
    node_type       VARCHAR(20)     NOT NULL                 COMMENT '节点类型: START/LLM/HTTP/CONDITION/END',
    config          JSON            DEFAULT NULL             COMMENT '节点配置(JSON)，不同类型结构不同',
    position_x      INT             DEFAULT 0                COMMENT '前端画布X坐标',
    position_y      INT             DEFAULT 0                COMMENT '前端画布Y坐标',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP                          COMMENT '创建时间',
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    INDEX idx_workflow_id (workflow_id),
    UNIQUE INDEX uk_workflow_node_key (workflow_id, node_key),
    CONSTRAINT fk_nodes_workflow FOREIGN KEY (workflow_id)
        REFERENCES workflow_definitions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流节点表';


-- ============================================================
-- 3. 工作流连线表
-- 连线定义节点之间的数据流向
-- source_port: 条件节点的输出端口(如 true/false)，普通节点为 NULL
-- ============================================================
CREATE TABLE IF NOT EXISTS workflow_edges (
    id              BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    workflow_id     BIGINT          NOT NULL                 COMMENT '所属工作流ID',
    source_node_id  BIGINT          NOT NULL                 COMMENT '起点节点ID',
    target_node_id  BIGINT          NOT NULL                 COMMENT '终点节点ID',
    source_port     VARCHAR(50)     DEFAULT NULL             COMMENT '输出端口(条件节点: true/false，普通节点: NULL)',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    INDEX idx_workflow_id (workflow_id),
    INDEX idx_source_node (source_node_id),
    INDEX idx_target_node (target_node_id),
    CONSTRAINT fk_edges_workflow FOREIGN KEY (workflow_id)
        REFERENCES workflow_definitions(id) ON DELETE CASCADE,
    CONSTRAINT fk_edges_source FOREIGN KEY (source_node_id)
        REFERENCES workflow_nodes(id) ON DELETE CASCADE,
    CONSTRAINT fk_edges_target FOREIGN KEY (target_node_id)
        REFERENCES workflow_nodes(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流连线表';


-- ============================================================
-- 4. 工作流执行记录表
-- 每次用户触发一个工作流运行，生成一条记录
-- status: PENDING/RUNNING/SUCCESS/FAILED/CANCELLED
-- ============================================================
CREATE TABLE IF NOT EXISTS workflow_executions (
    id              BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    workflow_id     BIGINT          NOT NULL                 COMMENT '执行的工作流ID',
    status          VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT '执行状态: PENDING/RUNNING/SUCCESS/FAILED/CANCELLED',
    input           JSON            DEFAULT NULL             COMMENT '输入参数(JSON)',
    output          JSON            DEFAULT NULL             COMMENT '最终输出(JSON)',
    error_message   TEXT            DEFAULT NULL             COMMENT '错误信息(失败时)',
    started_at      DATETIME        DEFAULT NULL             COMMENT '开始执行时间',
    finished_at     DATETIME        DEFAULT NULL             COMMENT '执行完成时间',
    duration_ms     INT             DEFAULT NULL             COMMENT '执行耗时(毫秒)',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    INDEX idx_workflow_id (workflow_id),
    INDEX idx_status (status),
    CONSTRAINT fk_exec_workflow FOREIGN KEY (workflow_id)
        REFERENCES workflow_definitions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工作流执行记录表';


-- ============================================================
-- 5. 节点执行记录表
-- 工作流执行过程中，每个节点的独立执行记录
-- 用于追踪每个节点的输入输出和耗时
-- ============================================================
CREATE TABLE IF NOT EXISTS node_executions (
    id              BIGINT          NOT NULL AUTO_INCREMENT  COMMENT '主键ID',
    execution_id    BIGINT          NOT NULL                 COMMENT '所属工作流执行ID',
    node_id         BIGINT          NOT NULL                 COMMENT '执行的节点ID',
    node_key        VARCHAR(50)     NOT NULL                 COMMENT '节点标识(冗余，方便查询)',
    node_type       VARCHAR(20)     NOT NULL                 COMMENT '节点类型(冗余，方便查询)',
    status          VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT '节点执行状态: PENDING/RUNNING/SUCCESS/FAILED/SKIPPED',
    input           JSON            DEFAULT NULL             COMMENT '节点输入(JSON)',
    output          JSON            DEFAULT NULL             COMMENT '节点输出(JSON)',
    error_message   TEXT            DEFAULT NULL             COMMENT '错误信息(失败时)',
    started_at      DATETIME        DEFAULT NULL             COMMENT '开始执行时间',
    finished_at     DATETIME        DEFAULT NULL             COMMENT '执行完成时间',
    duration_ms     INT             DEFAULT NULL             COMMENT '执行耗时(毫秒)',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    INDEX idx_execution_id (execution_id),
    INDEX idx_node_id (node_id),
    CONSTRAINT fk_node_exec_execution FOREIGN KEY (execution_id)
        REFERENCES workflow_executions(id) ON DELETE CASCADE,
    CONSTRAINT fk_node_exec_node FOREIGN KEY (node_id)
        REFERENCES workflow_nodes(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='节点执行记录表';
