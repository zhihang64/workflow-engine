-- ============================================================
-- workflow-engine 表结构验收 + 行为验证脚本
-- 用途：每次执行完 schema.sql 后跑一遍，确认"结构对"且"约束真的生效"
-- 用法：mysql -uroot -p1234 --protocol=TCP --default-character-set=utf8mb4 \
--           -D workflow_engine -t --force < db/verify-schema.sql
-- 注意：--force 必须加。脚本故意触发 1 个错误（⑨ 唯一键 1062），证明约束拦得住；
--       不加 --force 会在第一个错误处中断，后面的验证跑不到。
-- 安全性：行为验证全程在事务内，结尾 ROLLBACK，库里不留任何数据。
-- ============================================================


-- ============================================================
-- 第一部分：结构验收（只读，不影响数据）
-- ============================================================

-- ① 5 张表都在？引擎与排序规则对不对？
-- 期望：5 行，全 InnoDB / utf8mb4_0900_ai_ci
SELECT '① 表清单' AS 检查项, TABLE_NAME AS 表, ENGINE AS 引擎, TABLE_COLLATION AS 排序规则
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = 'workflow_engine'
ORDER BY TABLE_NAME;

-- ② 字段数对不对？
-- 期望：definitions 7 / nodes 10 / edges 6 / executions 11 / node_executions 14
SELECT '② 字段数' AS 检查项, TABLE_NAME AS 表, COUNT(*) AS 字段数
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'workflow_engine'
GROUP BY TABLE_NAME
ORDER BY TABLE_NAME;

-- ③ 索引对不对？重点看 uk_workflow_node_key 是不是两列复合唯一（NON_UNIQUE=0）
SELECT '③ 索引' AS 检查项, TABLE_NAME AS 表, INDEX_NAME AS 索引,
       GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) AS 列, NON_UNIQUE AS 非唯一
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = 'workflow_engine'
GROUP BY TABLE_NAME, INDEX_NAME, NON_UNIQUE
ORDER BY TABLE_NAME, INDEX_NAME;

-- ④ 外键对不对？期望 5 个，且 executions 不指向 definitions
--   （2026-09-15 定案：原方案里的 fk_node_exec_node 已去掉 → 6 个变 5 个，见 M1 笔记 §7.5）
--   逐个核对：fk_nodes_workflow / fk_edges_workflow / fk_edges_source / fk_edges_target / fk_node_exec_execution
SELECT '④ 外键' AS 检查项, CONSTRAINT_NAME AS 外键, TABLE_NAME AS 子表, COLUMN_NAME AS 列,
       REFERENCED_TABLE_NAME AS 父表, REFERENCED_COLUMN_NAME AS 父列
FROM information_schema.KEY_COLUMN_USAGE
WHERE TABLE_SCHEMA = 'workflow_engine' AND REFERENCED_TABLE_NAME IS NOT NULL
ORDER BY TABLE_NAME, CONSTRAINT_NAME;

-- ⑤ 时间字段精度对不对？期望 11 个 datetime(3)
-- 秒级 DATETIME 会让引擎算出的耗时永远是 0 或 1000
SELECT '⑤ 时间精度' AS 检查项, TABLE_NAME AS 表, COLUMN_NAME AS 时间列,
       COLUMN_TYPE AS 类型, COLUMN_DEFAULT AS 默认值
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'workflow_engine' AND DATA_TYPE = 'datetime'
ORDER BY TABLE_NAME, ORDINAL_POSITION;


-- ============================================================
-- 第二部分：行为验证（故意触发错误，验证约束真的生效）
-- 全程在事务内，结尾 ROLLBACK —— 库不留数据
-- ============================================================
START TRANSACTION;

-- 6) 默认值 / 自增 / 毫秒精度：只给 name，其余靠数据库兜底
-- 期望：status=DRAFT、version=1、created_at 带 3 位小数
INSERT INTO workflow_definitions (name, description) VALUES ('__verify__', '行为验证用，会被回滚');
SET @wf := LAST_INSERT_ID();
SELECT '⑥ 默认值' AS 检查项, status AS 状态, version AS 版本号,
       DATE_FORMAT(created_at,'%H:%i:%s.%f') AS created_at
FROM workflow_definitions WHERE id = @wf;

-- 7) JSON 列 + 复合唯一键的前置数据
INSERT INTO workflow_nodes (workflow_id, node_key, name, node_type, config, position_x, position_y)
VALUES (@wf,'start','开始','START',NULL,100,100),
       (@wf,'llm_1','大模型','LLM', JSON_OBJECT('prompt','你好','temperature',0.7),300,100);
SET @n_llm := (SELECT id FROM workflow_nodes WHERE workflow_id = @wf AND node_key = 'llm_1');
SELECT '⑦ JSON 列' AS 检查项, node_key AS 节点键, config AS 配置
FROM workflow_nodes WHERE workflow_id = @wf ORDER BY node_key;

-- 8) ON UPDATE CURRENT_TIMESTAMP(3) 会不会自动刷新？
-- 期望：updated_at > created_at
SELECT SLEEP(0.05);
UPDATE workflow_definitions SET name = '__verify__-改名' WHERE id = @wf;
SELECT '⑧ 自动刷新' AS 检查项,
       DATE_FORMAT(created_at,'%H:%i:%s.%f') AS created_at,
       DATE_FORMAT(updated_at,'%H:%i:%s.%f') AS updated_at,
       IF(updated_at > created_at,'OK','失败！未被刷新') AS 结论
FROM workflow_definitions WHERE id = @wf;

-- 9) 复合唯一键拦不拦重复 node_key？
-- 期望：ERROR 1062 ... Duplicate entry '<wf>-start' for key 'uk_workflow_node_key'
INSERT INTO workflow_nodes (workflow_id, node_key, name, node_type) VALUES (@wf,'start','重复','START');

-- 10) 外键 CASCADE：删执行记录应带走它的节点明细
INSERT INTO workflow_executions (workflow_id, input) VALUES (@wf, JSON_OBJECT('q','hi'));
SET @ex := LAST_INSERT_ID();
INSERT INTO node_executions (execution_id, node_id, node_key, node_type) VALUES (@ex, @n_llm, 'llm_1', 'LLM');
DELETE FROM workflow_executions WHERE id = @ex;
SELECT '⑩ 级联删除' AS 检查项, COUNT(*) AS 明细残留_应为0
FROM node_executions WHERE execution_id = @ex;

-- 11) ⭐ 关键验证：有执行历史时，工作流定义能不能删掉？
--   设计决策（2026-09-15 定案 · 方案 A）：node_executions.node_id 刻意【不建外键】，
--   所以这里应当【执行成功】—— 图纸（定义 + 节点 + 连线）被级联清掉，
--   而执行明细作为审计数据保留下来（靠冗余的 node_key / node_type 仍可读）。
--   期望：定义残留 0 / 节点残留 0 / 连线残留 0
--   ⚠️ 若这里报 ERROR 1451，说明 node_id 又被加回了外键 → 有历史的工作流将永远删不掉。
INSERT INTO workflow_executions (workflow_id) VALUES (@wf);
SET @ex2 := LAST_INSERT_ID();
INSERT INTO node_executions (execution_id, node_id, node_key, node_type) VALUES (@ex2, @n_llm, 'llm_1', 'LLM');
DELETE FROM workflow_definitions WHERE id = @wf;
SELECT '⑪ 删定义' AS 检查项,
       (SELECT COUNT(*) FROM workflow_definitions WHERE id = @wf) AS 定义残留,
       (SELECT COUNT(*) FROM workflow_nodes WHERE workflow_id = @wf) AS 节点残留,
       (SELECT COUNT(*) FROM workflow_edges WHERE workflow_id = @wf) AS 连线残留;

-- 12) 图纸没了，执行历史还在不在？（审计数据应当幸存）
SELECT '⑫ 历史幸存' AS 检查项,
       (SELECT COUNT(*) FROM workflow_executions WHERE id = @ex2) AS 执行记录,
       (SELECT COUNT(*) FROM node_executions WHERE execution_id = @ex2) AS 节点明细,
       (SELECT node_key FROM node_executions WHERE execution_id = @ex2) AS 冗余节点键;

ROLLBACK;
SELECT '回滚完成' AS 阶段,
       (SELECT COUNT(*) FROM workflow_definitions) AS 定义表行数,
       (SELECT COUNT(*) FROM workflow_nodes) AS 节点表行数;
