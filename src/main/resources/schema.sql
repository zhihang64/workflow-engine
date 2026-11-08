-- ============================================================
-- workflow-engine 数据库初始化脚本
-- 依据：docs/04-详细设计说明书-LLD.md §2
-- 执行方式：手工执行（Spring Boot 默认不会自动跑）
--            mysql -uroot -p --default-character-set=utf8mb4 < schema.sql
-- ⚠️ 本脚本首句是 DROP DATABASE，会清空 workflow_engine 整库（仅限开发/测试环境）
-- ============================================================

DROP DATABASE IF EXISTS workflow_engine;
CREATE DATABASE workflow_engine
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE workflow_engine;


-- ---------- 1. 工作流定义 ----------
CREATE TABLE workflow_definitions (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    name         VARCHAR(100)    NOT NULL                COMMENT '工作流名称',
    description  VARCHAR(500)    NULL                    COMMENT '工作流描述',
    status       VARCHAR(20)     NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT-草稿/ACTIVE-已发布/ARCHIVED-归档',
    version      INT             NOT NULL DEFAULT 1      COMMENT '定义版本号，每次修改+1',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作流定义（图纸）';


-- ---------- 2. 工作流节点 ----------
CREATE TABLE workflow_nodes (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    workflow_id  BIGINT UNSIGNED NOT NULL                COMMENT '所属工作流ID',
    node_key     VARCHAR(50)     NOT NULL                COMMENT '节点业务键（同一工作流内唯一，如start/llm_1）',
    name         VARCHAR(100)    NOT NULL                COMMENT '节点显示名',
    node_type    VARCHAR(20)     NOT NULL                COMMENT '节点类型：START/END/LLM/HTTP/CONDITION',
    config       JSON            NULL                    COMMENT '节点配置（JSON，按类型不同）',
    position_x   INT             NULL                    COMMENT '画布坐标 X',
    position_y   INT             NULL                    COMMENT '画布坐标 Y',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_workflow_node_key (workflow_id, node_key),
    KEY idx_workflow_id (workflow_id),
    CONSTRAINT fk_nodes_workflow FOREIGN KEY (workflow_id)
        REFERENCES workflow_definitions (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作流节点（图纸上的方块）';


-- ---------- 3. 工作流连线 ----------
CREATE TABLE workflow_edges (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    workflow_id    BIGINT UNSIGNED NOT NULL                COMMENT '所属工作流 ID',
    source_node_id BIGINT UNSIGNED NOT NULL                COMMENT '源节点 ID',
    target_node_id BIGINT UNSIGNED NOT NULL                COMMENT '目标节点 ID',
    source_port    VARCHAR(50)     NULL                    COMMENT '源端口（条件分支 true/false，普通连线为空）',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_workflow_id (workflow_id),
    KEY idx_source_node (source_node_id),
    KEY idx_target_node (target_node_id),
    CONSTRAINT fk_edges_workflow FOREIGN KEY (workflow_id)
        REFERENCES workflow_definitions (id) ON DELETE CASCADE,
    CONSTRAINT fk_edges_source FOREIGN KEY (source_node_id)
        REFERENCES workflow_nodes (id) ON DELETE CASCADE,
    CONSTRAINT fk_edges_target FOREIGN KEY (target_node_id)
        REFERENCES workflow_nodes (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工作流连线（图纸上的箭头）';


-- ---------- 4. 执行实例 ----------
CREATE TABLE workflow_executions (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    workflow_id   BIGINT UNSIGNED NOT NULL                COMMENT '工作流定义 ID（不建外键，保留审计）',
    status        VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING/RUNNING/SUCCESS/FAILED/CANCELLED',
    input         JSON            NULL                    COMMENT '执行入参',
    output        JSON            NULL                    COMMENT '最终输出',
    error_message TEXT            NULL                    COMMENT '失败原因',
    started_at    DATETIME(3)     NULL                    COMMENT '开始时间',
    finished_at   DATETIME(3)     NULL                    COMMENT '结束时间',
    duration_ms   INT             NULL                    COMMENT '总耗时（毫秒）',
    version       INT             NOT NULL DEFAULT 0      COMMENT '乐观锁版本号',
    trace_id      VARCHAR(64)     NULL                    COMMENT '全链路追踪 ID（V1.1；串 HTTP→异步→节点→日志）',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_workflow_id (workflow_id),
    KEY idx_status (status),
    KEY idx_trace_id (trace_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='执行实例（每次跑记一笔）';


-- ---------- 5. 节点执行明细 ----------
CREATE TABLE node_executions (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    execution_id  BIGINT UNSIGNED NOT NULL                COMMENT '所属执行 ID',
    node_id       BIGINT UNSIGNED NOT NULL                COMMENT '节点 ID',
    node_key      VARCHAR(50)     NOT NULL                COMMENT '节点业务键（冗余，查历史免 join）',
    node_type     VARCHAR(20)     NOT NULL                COMMENT '节点类型（冗余）',
    status        VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING/RUNNING/SUCCESS/FAILED/SKIPPED/CANCELLED',
    input         JSON            NULL                    COMMENT '节点输入',
    output        JSON            NULL                    COMMENT '节点输出',
    error_message TEXT            NULL                    COMMENT '失败原因',
    retry_count   INT             NOT NULL DEFAULT 0      COMMENT '已重试次数',
    started_at    DATETIME(3)     NULL                    COMMENT '开始时间',
    finished_at   DATETIME(3)     NULL                    COMMENT '结束时间',
    duration_ms   INT             NULL                    COMMENT '耗时（毫秒）',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_execution_id (execution_id),
    KEY idx_node_id (node_id),
    -- 注意：node_id 刻意【不建外键】。理由见 M1 笔记 §3.2 决策 1 ——
    -- 节点执行明细是审计数据，独立于图纸存在（node_key / node_type 已冗余存一份，不 join 也能读历史）。
    -- 若给 node_id 建外键（默认 RESTRICT），删 workflow_definitions 时级联删除 workflow_nodes
    -- 会被它掐死 → 有执行历史的工作流永远删不掉（实测 ERROR 1451）。
    CONSTRAINT fk_node_exec_execution FOREIGN KEY (execution_id)
        REFERENCES workflow_executions (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='节点执行明细（每个方块跑一次记一笔）';
