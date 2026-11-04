# 08D · M4 定义管理 CRUD —— 学习向手把手实施指南

> **学习模式说明（先读这一段）**
> 这份文档是给你**照着学、照着敲**的。每一步都给你**完整答案代码** + **为什么这么写** + **🤔 自查题**。
> 规矩和 08A / 08B / 08C 一样：
> - **文档里给完整答案**——你要看懂，然后**自己在项目里敲一遍**，别复制粘贴跑，手打才是学习。
> - **项目里的代码由你自己填**，我不代写 src。
> - 遇到 🤔 自查题，先自己答，再翻到本节末尾的「✅ 参考答案」对一下。
>
> 这一章补的是**最后一块业务拼图**——工作流定义的增删改查（CRUD）。前面 M1~M3 已经能把「已存在的图」跑起来、能取消、能恢复、能推 SSE；但**图从哪来**？现在只能靠手写 SQL 往 `workflow_definitions` / `workflow_nodes` / `workflow_edges` 三张表里插数据。M4 做完，前端（或 curl）就能把一张图整张提交上来、查出来、发布、改名、删掉。

---

## §0 现在是什么 / 要变成什么 / 为什么

### 0.1 现在是什么（M3 收工时的状态）

| 能力 | 现状 | 证据 |
|------|------|------|
| 数据层（三张定义表） | ✅ | `workflow_definitions` / `workflow_nodes` / `workflow_edges` 建表完成，实体 + Mapper 齐全 |
| 引擎执行 | ✅ | `DagScheduler` + 三/五执行器 + `ExecutionServiceImpl` 落库 + SSE |
| **定义管理 REST** | ❌ **只有 package-info** | `controller/` 目录只有 `ExecutionController`，**没有** `WorkflowDefinitionController` |
| **定义管理 Service** | ❌ **只有 package-info** | `service/impl/` 目录只有 `ExecutionServiceImpl`，**没有** `WorkflowService` |
| **全局异常处理器** | ❌ | 全项目 `grep -rl ControllerAdvice src/main` 为空 → 现在抛什么异常都返回 Spring 默认 500 JSON，不符合 §4.4 错误码表 |

> ⚠️ LLD §4.1 已经把目标态契约写好了（6 个端点），但**代码一行没有**——现在直接 `curl POST /api/workflows` 会 404。M4 就是把这 6 个端点真正落地。

### 0.2 要变成什么（M4 完成态）

1. **六个 REST 端点全部可用**：创建 / 列表 / 详情（含节点+连线）/ 发布归档 / 改名 / 删除。
2. **创建是事务**：一张图 = 定义 + 若干节点 + 若干连线，必须「要么全成功、要么全回滚」，绝不允许出现「定义插了但节点没插」的半张图。
3. **发布时做 DAG 校验**：有环、多入口、不连通 → 拒绝发布（复用现成的 `TopologicalSorter`，不重复造轮子）。
4. **删除有执行记录时返回 409**：有历史执行的工作流不能随便删（会失去审计链）。
5. **统一错误码**：用一个 `@RestControllerAdvice` 把参数错、找不到、状态冲突、DAG 非法分别映射成 §4.4 里的 HTTP 状态码。

### 0.3 为什么这样设计是安全的（一句一句讲）

- **为什么「创建」必须是一个事务**：定义、节点、连线是**三张表的写入**。如果定义插成功、节点插到一半数据库抖了一下，你会得到一张「有名字但没有节点」的空壳图，前端画布打开是空白、引擎执行报「工作流没有任何节点」。`@Transactional` 让这三步同生共死。
- **为什么「发布」才做 DAG 校验，而不是「创建」时就卡**：用户画图是**迭代**的——可能先存个草稿（只有两个节点还没连线），过会儿再补。如果创建就强校验 DAG，草稿根本存不进去。所以**创建只存（结构可以临时不完整），发布才校验（这一刻要求它是合法的、能跑的图）**。这也是 `status` 字段存在的意义：`DRAFT`（草稿，可乱）→ `PUBLISHED`（已发布，必须合法）。
- **为什么删除要判执行记录**：`workflow_executions` 里有指向这张图的执行历史。硬删定义，历史执行就变成孤儿（查详情时 `workflowId` 指向空气）。生产上这叫「破坏审计链」，所以**有执行记录就不给删，返回 409 让用户先归档而不是删**。
- **为什么用 `@RestControllerAdvice` 而不是每个 Controller 里 `try-catch`**：异常是**跨切面**的横切关注点。写在一个 Advice 里，所有 Controller 抛的同类异常都走同一套映射，改一处全生效；散在每个方法里必然漏、必然不一致。

---

## §1 改动全景（先看全局，再逐块下手）

| # | 文件 | 动作 | 一句话 |
|---|------|------|--------|
| 1 | `dto/`（新建包） | 新建 | 4 个 DTO record：`CreateWorkflowRequest` / `WorkflowDetailVO` / `NodeDTO` / `EdgeDTO` |
| 2 | `service/WorkflowService.java`（新建） | 新建 | 接口：`create / list / detail / updateStatus / updateName / delete` |
| 3 | `service/impl/WorkflowServiceImpl.java`（新建） | 新建 | 实现（创建带 `@Transactional`） |
| 4 | `controller/WorkflowDefinitionController.java`（新建） | 新建 | 6 个端点 |
| 5 | `common/GlobalExceptionHandler.java`（新建） | 新建 | `@RestControllerAdvice` 统一错误码 |
| 6 | `docs/00-文档索引.md` / `docs/08-项目计划与里程碑.md` | 改 | 状态同步 |
| 7 | 测试 | 新建 | `WorkflowServiceTest`（@SpringBootTest 事务回滚） |

> **建议落地顺序**：4（DTO）→ 6（Service 接口）→ 7（Service 实现）→ 8（Controller）→ 9（全局异常）→ 逐段 curl 验证 → 10（测试）。
> **一小步一验证**，别一口气写完再编译。每节末尾有「本步验证」。

**最终文件树（M4 新增部分）**：
```
src/main/java/com/workflow/engine/
├── common/
│   └── GlobalExceptionHandler.java        ← 新建
├── controller/
│   └── WorkflowDefinitionController.java  ← 新建
├── dto/
│   ├── CreateWorkflowRequest.java         ← 新建（请求体）
│   ├── WorkflowDetailVO.java              ← 新建（详情响应）
│   ├── NodeDTO.java                       ← 新建
│   └── EdgeDTO.java                       ← 新建
└── service/
    ├── WorkflowService.java               ← 新建（接口）
    └── impl/
        └── WorkflowServiceImpl.java       ← 新建（实现）
```

---

## §2 步骤 1：定义 4 个 DTO（请求/响应对象）

### 2.1 为什么要有 DTO，不直接用实体

实体（`WorkflowDefinition` / `WorkflowNode` / `WorkflowEdge`）是**数据库表的镜像**，字段里带着 `createdAt`、`updatedAt`、`version` 这些**服务端自己管的字段**。如果直接拿实体当请求体接收入参，前端就能传 `id`、`version` 来干扰（比如创建时硬塞一个 `id`，或有心人改 `version` 绕过乐观锁）。

DTO 是**收窄后的契约**：请求只暴露「前端能决定什么」，响应只暴露「前端需要的」。这叫**输入消毒 + 输出裁剪**，是接口层的安全边界。

### 2.2 四个 DTO 的完整代码

**① `src/main/java/com/workflow/engine/dto/NodeDTO.java`**——创建图时前端传过来的一个节点：

```java
package com.workflow.engine.dto;

/**
 * 创建/查询工作流时的「节点」传输对象。
 *
 * <p>为什么用它而不是直接用 {@link com.workflow.engine.model.entity.WorkflowNode} 实体？
 * 实体里有 id / workflowId / createdAt / updatedAt 这些「服务端自己管」的字段。
 * 创建时前端不该也不能决定 id 和 workflowId（由服务端生成/回填），
 * 所以这里只保留前端真正能填的 5 个字段，做输入消毒。
 *
 * @param nodeKey   节点业务键（同一张图内唯一，如 "start" / "llm_1" / "end"）
 * @param name      节点显示名
 * @param nodeType  节点类型（START/END/LLM/HTTP/CONDITION，枚举名的大写字符串）
 * @param config    节点配置（JSON 字符串；START/END 可为 null）
 * @param positionX 画布 x 坐标（可空）
 * @param positionY 画布 y 坐标（可空）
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
```

**② `src/main/java/com/workflow/engine/dto/EdgeDTO.java`**——前端传的一条连线：

```java
package com.workflow.engine.dto;

/**
 * 创建/查询工作流时的「连线」传输对象。
 *
 * <p><b>关键：连线用 nodeKey 指代，不用数据库 id。</b>
 * 因为创建时前端拿不到节点在数据库里的自增 id（还没插），只能用它自己知道的两个 nodeKey
 * 来表达「从 A 指向 B」。Service 层插入节点后拿到 id，再翻译成 sourceNodeId/targetNodeId。
 *
 * @param sourceNodeKey 起点节点的 nodeKey
 * @param targetNodeKey 终点节点的 nodeKey
 * @param sourcePort    出边端口（条件分支用 "true"/"false"；普通节点为 null）
 */
public record EdgeDTO(
        String sourceNodeKey,
        String targetNodeKey,
        String sourcePort
) {
}
```

**③ `src/main/java/com/workflow/engine/dto/CreateWorkflowRequest.java`**——创建图时的整个请求体：

```java
package com.workflow.engine.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 创建一张工作流的请求体：定义信息 + 全部节点 + 全部连线，一次性提交。
 *
 * <p>用 record + Bean Validation 注解：Controller 方法参数上加 {@code @Valid}，
 * Spring 会在进方法体之前就校验这些约束，不通过直接抛 MethodArgumentNotValidException
 * （最终被 GlobalExceptionHandler 映射成 400 / 错误码 1001）。
 *
 * @param name        工作流名称（必填）
 * @param description 描述（可空）
 * @param nodes       全部节点（至少 1 个）
 * @param edges       全部连线（可为空数组——比如只画了一个节点还没连）
 */
public record CreateWorkflowRequest(
        @NotBlank(message = "工作流名称不能为空")
        String name,

        String description,

        @NotEmpty(message = "至少要有 1 个节点")
        @Valid
        List<NodeDTO> nodes,

        @Valid
        List<EdgeDTO> edges
) {
}
```

**④ `src/main/java/com/workflow/engine/dto/WorkflowDetailVO.java`**——查询详情时的响应对象：

```java
package com.workflow.engine.dto;

import com.workflow.engine.model.entity.WorkflowDefinition;

import java.util.List;

/**
 * 工作流详情响应：定义 + 节点列表 + 连线列表，一次性返回给前端画布渲染。
 *
 * <p>为什么「详情」要返回三样东西：前端画布需要「定义（画布标题/状态）+ 节点（图上的框）+ 连线（框之间的箭头）」
 * 才能完整重绘一张图。分开查会让前端发三次请求，不如一个接口打齐。
 *
 * <p>节点/连线这里复用 NodeDTO / EdgeDTO（前端拿到的是 nodeKey 粒度，与创建入参对称，
 * 前端「存什么就取回什么」，改图时不用做 id↔key 的二次翻译）。
 *
 * @param definition 定义本体（含 id/status/version/时间戳）
 * @param nodes      节点列表
 * @param edges      连线列表
 */
public record WorkflowDetailVO(
        WorkflowDefinition definition,
        List<NodeDTO> nodes,
        List<EdgeDTO> edges
) {
}
```

### 2.3 本步验证

`mvn -q -o compile` 应 EXIT=0（此时只有 DTO，还没人用它，但语法必须过）。

> 🤔 **自查题 1**：为什么 `EdgeDTO` 用 `sourceNodeKey` 而不是 `sourceNodeId`？
> 🤔 **自查题 2**：`CreateWorkflowRequest` 上 `@NotEmpty` 加在 `nodes` 上，`edges` 却什么注解都没加——为什么？
> 🤔 **自查题 3**：`WorkflowDetailVO` 复用了 `NodeDTO` 返回节点，而不是新建一个 `NodeDetailVO`——好处和代价各是什么？

---

## §3 步骤 2：Service 接口

### 3.1 为什么先定接口

接口是**契约**：Controller 只依赖 `WorkflowService` 这个接口，不依赖实现类。这样测试能 mock、以后换实现（比如换成带缓存的）Controller 一行不用改。这是依赖倒置的基本功。

### 3.2 完整代码

**`src/main/java/com/workflow/engine/service/WorkflowService.java`**

```java
package com.workflow.engine.service;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.model.entity.WorkflowDefinition;

import java.util.List;

/**
 * 工作流「定义管理」的业务接口：增删改查一张流程图本身（不涉及执行）。
 *
 * <p>注意与 {@link ExecutionService} 的分工：本接口管「图长什么样」，ExecutionService 管「把图跑起来」。
 * 二者操作的表也不同（这里定义三表，那边执行两表）。
 */
public interface WorkflowService {

    /**
     * 创建一张工作流（定义 + 节点 + 连线，事务内一起写）。
     *
     * @param request 请求体
     * @return 新建工作的 id
     */
    Long create(CreateWorkflowRequest request);

    /** 查询所有工作流的定义列表（不含节点/连线，列表页只需概要）。 */
    List<WorkflowDefinition> list();

    /**
     * 查询一张工作流的完整详情（定义 + 节点 + 连线）。
     *
     * @param id 工作流 id
     * @return 详情；不存在返回 null（由 Controller 决定抛 404）
     */
    WorkflowDetailVO detail(Long id);

    /**
     * 发布 / 归档：改状态，并在发布时做 DAG 校验。
     *
     * @param id          工作流 id
     * @param targetStatus 目标状态（PUBLISHED / ARCHIVED / DRAFT）
     */
    void updateStatus(Long id, String targetStatus);

    /** 改名。 */
    void updateName(Long id, String newName);

    /**
     * 删除一张工作流（定义 + 节点 + 连线）。
     * 有执行记录时抛异常（映射成 409），由 Controller 转成响应。
     *
     * @param id 工作流 id
     */
    void delete(Long id);
}
```

### 3.3 本步验证

`mvn -q -o compile` —— 会报「`WorkflowServiceImpl` 不存在」吗？不会：接口本身能单独编译通过（没有实现类也不影响接口编译）。EXIT=0 即可。

> 🤔 **自查题 4**：为什么 `detail` 找不到时返回 `null`，而不是直接 `throw new IllegalArgumentException`？这两种做法分别把「404 的职责」放在了哪一层？

---

## §4 步骤 3：Service 实现（核心，含事务与 DAG 校验）

### 4.1 为什么创建要 `@Transactional`，且 nodeKey→id 要做映射

- **`@Transactional`**：见 §0.3——三表写入同生共死。方法上加注解即可，Spring 用 AOP 代理包住整个方法，任何一步抛异常就整体回滚。
- **nodeKey→id 映射**：`EdgeDTO` 传的是 nodeKey（前端此刻还没有 id），但 `workflow_edges` 表里存的是 `sourceNodeId`/`targetNodeId`（数据库 id）。所以插入每个节点后，把 `nodeKey → 自增 id` 记进一个 `Map`，然后遍历 edges，用映射把 nodeKey 翻译成 id 再插入边。
- **DAG 校验复用 `TopologicalSorter`**：它已经能「有环就抛 `CyclicGraphException`」，发布时直接调它即可，不用自己写 DFS。

### 4.2 完整代码

**`src/main/java/com/workflow/engine/service/impl/WorkflowServiceImpl.java`**

```java
package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
 * {@link WorkflowService} 的实现。
 *
 * <p>三个设计要点：
 * <ol>
 *   <li><b>create 加 @Transactional</b>：定义 + 节点 + 连线三表一起写，任一步失败整体回滚，
 *       绝不出现「有定义没节点」的半张图。</li>
 *   <li><b>nodeKey→id 翻译</b>：前端连线用 nodeKey 表达（此时还没有数据库 id），
 *       插入节点后建一个 {@code Map<String,Long>}，再翻译成 workflow_edges 需要的 sourceNodeId/targetNodeId。</li>
 *   <li><b>发布校验复用 TopologicalSorter</b>：有环直接抛 CyclicGraphException，
 *       被 GlobalExceptionHandler 映射成 400/1002，不自己重写图算法。</li>
 * </ol>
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

    // ==================== 创建 ====================

    @Override
    @Transactional   // ← 三表写入同生共死，缺了它就会出现「半张图」
    public Long create(CreateWorkflowRequest request) {
        // 1) 先插定义，拿到自增 id；新图默认 DRAFT（草稿），version 从 0 开始
        WorkflowDefinition def = new WorkflowDefinition();
        def.setName(request.name());
        def.setDescription(request.description());
        def.setStatus("DRAFT");
        def.setVersion(0);
        definitionMapper.insert(def);
        Long workflowId = def.getId();

        // 2) 插节点，同时记下 nodeKey → 数据库自增 id 的映射（下一步翻译连线要用）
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
            // 同一张图内 nodeKey 必须唯一，重复会覆盖 → 这里检测一下，提前拦脏数据
            if (keyToId.put(n.nodeKey(), node.getId()) != null) {
                throw new IllegalArgumentException("节点 nodeKey 重复：" + n.nodeKey());
            }
        }

        // 3) 插连线：把 EdgeDTO 的 nodeKey 翻译成数据库 id
        if (request.edges() != null) {
            for (EdgeDTO e : request.edges()) {
                Long srcId = keyToId.get(e.sourceNodeKey());
                Long tgtId = keyToId.get(e.targetNodeKey());
                if (srcId == null || tgtId == null) {
                    throw new IllegalArgumentException(
                            "连线引用了不存在的节点：" + e.sourceNodeKey() + " -> " + e.targetNodeKey());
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

    // ==================== 查询 ====================

    @Override
    public List<WorkflowDefinition> list() {
        // 按 id 倒序：最新建的排前面，符合「列表页」直觉
        return definitionMapper.selectList(
                Wrappers.<WorkflowDefinition>lambdaQuery().orderByDesc(WorkflowDefinition::getId));
    }

    @Override
    public WorkflowDetailVO detail(Long id) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            return null;   // 交给 Controller 决定 404
        }
        // 查节点：按 id 升序（保持创建顺序，画布渲染稳定）
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery()
                        .eq(WorkflowNode::getWorkflowId, id)
                        .orderByAsc(WorkflowNode::getId));
        // 查连线
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, id));

        // 数据库 id → nodeKey（把边表里的 id 反翻译回前端认识的 nodeKey，让详情与创建入参对称）
        Map<Long, String> idToKey = new HashMap<>();
        for (WorkflowNode n : nodes) {
            idToKey.put(n.getId(), n.getNodeKey());
        }

        List<NodeDTO> nodeDTOs = new ArrayList<>();
        for (WorkflowNode n : nodes) {
            nodeDTOs.add(new NodeDTO(n.getNodeKey(), n.getName(), n.getNodeType(),
                    n.getConfig(), n.getPositionX(), n.getPositionY()));
        }
        List<EdgeDTO> edgeDTOs = new ArrayList<>();
        for (WorkflowEdge e : edges) {
            edgeDTOs.add(new EdgeDTO(
                    idToKey.get(e.getSourceNodeId()),
                    idToKey.get(e.getTargetNodeId()),
                    e.getSourcePort()));
        }
        return new WorkflowDetailVO(def, nodeDTOs, edgeDTOs);
    }

    // ==================== 发布 / 归档 ====================

    @Override
    public void updateStatus(Long id, String targetStatus) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + id);
        }
        // 只有「发布」这一跃迁需要保证图是合法的（能跑）；归档/回草稿不校验
        if ("PUBLISHED".equals(targetStatus)) {
            validateDag(id);
        }
        def.setStatus(targetStatus);
        definitionMapper.updateById(def);
    }

    /**
     * DAG 校验：把该工作流的节点与连线喂给 TopologicalSorter，有环会抛 CyclicGraphException。
     *
     * <p>为什么不自己写 DFS 判环：TopologicalSorter 已经实现了 Kahn 算法 + 环检测，
     * 重复造轮子既容易错也和引擎的判定口径不一致（发布校验和执行排序必须是同一套规则）。
     */
    private void validateDag(Long workflowId) {
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法发布");
        }
        // 建 id → key，把边翻译成 sorter 要的 [sourceKey, targetKey]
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
        TopologicalSorter.sort(nodeKeys, edgePairs);   // 有环 → 抛 CyclicGraphException
    }

    // ==================== 改名 ====================

    @Override
    public void updateName(Long id, String newName) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + id);
        }
        def.setName(newName);
        definitionMapper.updateById(def);
    }

    // ==================== 删除 ====================

    @Override
    @Transactional   // 删三表也要一起成功/失败
    public void delete(Long id) {
        WorkflowDefinition def = definitionMapper.selectById(id);
        if (def == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + id);
        }
        // 有执行记录就不让删：否则 workflow_executions 里的行会变成孤儿（破坏审计链）
        Long execCount = executionMapper.selectCount(
                Wrappers.<WorkflowExecution>lambdaQuery().eq(WorkflowExecution::getWorkflowId, id));
        if (execCount != null && execCount > 0) {
            throw new IllegalStateException("该工作流已有 " + execCount + " 条执行记录，不能删除（请改为归档）");
        }
        // 顺序：边 → 节点 → 定义（先删有外键引用的子表）
        edgeMapper.delete(Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, id));
        nodeMapper.delete(Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, id));
        definitionMapper.deleteById(id);
    }
}
```

### 4.3 本步验证

`mvn -q -o compile` → 应 EXIT=0（`IllegalArgumentException` / `IllegalStateException` / `CyclicGraphException` 都是 JDK 或已有类，不需新建）。

> 🤔 **自查题 5**：`create` 里为什么「先插节点拿到 id、再插边」？如果反过来先插边会怎样？
> 🤔 **自查题 6**：`delete` 用了 `selectCount` 判执行记录，为什么不用「直接删、靠外键约束报错」？两种做法对「友好错误提示」的影响分别是什么？
> 🤔 **自查题 7**：`validateDag` 里为什么 `edgePairs` 里可能出现 `null`（如果边的 sourceNodeId 在节点表里找不到）？这种脏数据会怎么表现？

---

## §5 步骤 4：Controller（6 个端点）

### 5.1 为什么 Controller 要薄

Controller 只做三件事：**接参数 → 交给 Service → 转响应**。业务判断、事务、校验全部下沉到 Service（或全局异常）。Controller 越薄，越好测、越不容易改坏。这里唯一留在 Controller 的逻辑是「detail 返回 null → 转成 404 语义的异常」，因为「HTTP 状态码怎么表达」是接口层的职责。

### 5.2 完整代码

**`src/main/java/com/workflow/engine/controller/WorkflowDefinitionController.java`**

```java
package com.workflow.engine.controller;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.WorkflowDetailVO;
import com.workflow.engine.model.entity.WorkflowDefinition;
import com.workflow.engine.service.WorkflowService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 工作流「定义管理」控制器：6 个端点，契约见 LLD §4.1。
 *
 * <pre>
 * POST   /api/workflows                     创建（事务）
 * GET    /api/workflows                     列表
 * GET    /api/workflows/{id}                详情（含节点+连线）
 * PUT    /api/workflows/{id}/status?status= 发布/归档（发布时做 DAG 校验）
 * PUT    /api/workflows/{id}/name           改名
 * DELETE /api/workflows/{id}                删除（有执行记录时 409）
 * </pre>
 *
 * <p>Controller 保持「薄」：只做「接参 → 调 Service → 转响应」，
 * 异常统一交给 GlobalExceptionHandler 映射错误码，不在这里 try-catch。
 */
@RestController
@RequestMapping("/api/workflows")
public class WorkflowDefinitionController {

    private final WorkflowService workflowService;

    public WorkflowDefinitionController(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    /** 创建：返回新建 id（201 Created）。 */
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateWorkflowRequest request) {
        Long id = workflowService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    /** 列表：返回全部定义（不含节点/连线）。 */
    @GetMapping
    public List<WorkflowDefinition> list() {
        return workflowService.list();
    }

    /** 详情：含节点 + 连线；不存在抛 IllegalArgumentException（全局处理器转 404）。 */
    @GetMapping("/{id}")
    public WorkflowDetailVO detail(@PathVariable Long id) {
        WorkflowDetailVO vo = workflowService.detail(id);
        if (vo == null) {
            // 用 IllegalArgumentException 表达「找不到」并不理想（那是 400），
            // 但它能复用同一个 String 消息通道；若你在 §6 里想区分 404，可换成 NoSuchElementException，
            // 并在 GlobalExceptionHandler 里单独映射。这里保持一致：不存在 → 404 由 handler 判。
            throw new WorkflowNotFoundException("工作流不存在：id=" + id);
        }
        return vo;
    }

    /** 发布 / 归档：?status=PUBLISHED|ARCHIVED|DRAFT。 */
    @PutMapping("/{id}/status")
    public Map<String, Object> updateStatus(@PathVariable Long id, @RequestParam String status) {
        workflowService.updateStatus(id, status);
        return Map.of("id", id, "status", status);
    }

    /** 改名：?name=新名字。 */
    @PutMapping("/{id}/name")
    public Map<String, Object> updateName(@PathVariable Long id, @RequestParam String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("新名称不能为空");
        }
        workflowService.updateName(id, name);
        return Map.of("id", id, "name", name);
    }

    /** 删除：成功返回 204；有执行记录抛 IllegalStateException（全局处理器转 409）。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        workflowService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
```

> ⚠️ **注意上面用到一个 `WorkflowNotFoundException`**——为了让 404 和 400 语义分开，我们新建一个小异常类。它是 Controller 层的语义标记，放 `controller` 包即可。

**`src/main/java/com/workflow/engine/controller/WorkflowNotFoundException.java`（新建）**

```java
package com.workflow.engine.controller;

/**
 * 「工作流不存在」语义异常。
 *
 * <p>为什么要单独建一个：{@code IllegalArgumentException} 在全局处理器里映射成 400（参数错），
 * 但「查不到」在 HTTP 语义里应是 404。分一个类出来，GlobalExceptionHandler 才能把两者分开映射，
 * 前端据此区分「你传错了」和「这个 id 根本不存在」。
 */
public class WorkflowNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WorkflowNotFoundException(String message) {
        super(message);
    }
}
```

### 5.3 本步验证

`mvn -q -o compile` → EXIT=0。此时 Service/Controller/异常类都齐了，应用能启动（`mvn -o spring-boot:run` 或直接 main）。

> 🤔 **自查题 8**：为什么 `create` 返回 `201 Created` 而不是 `200 OK`？`delete` 返回 `204` 又是什么意思？
> 🤔 **自查题 9**：`updateStatus` 和 `updateName` 都用 `@RequestParam` 而不是请求体，这样设计对一个「只改一个字段」的操作有什么好处？代价是什么？

---

## §6 步骤 5：全局异常处理器（统一错误码）

### 6.1 为什么必须有它

没有它，所有异常都是 Spring 默认的 `500 Internal Server Error` + 一坨堆栈。前端根本分不清「是我参数传错了（400）」还是「服务崩了（500）」。LLD §4.4 定义了一张错误码表，`@RestControllerAdvice` 就是把这张表**编码成代码**的地方——一个类集中决定「什么异常 → 什么 HTTP 状态 + 什么业务码」。

### 6.2 完整代码

**`src/main/java/com/workflow/engine/common/GlobalExceptionHandler.java`（新建包 `common`）**

```java
package com.workflow.engine.common;

import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.engine.CyclicGraphException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 全局异常处理器：把异常映射成统一错误码（对照 LLD §4.4）。
 *
 * <pre>
 * 1001 / 400  参数校验失败（@Valid 不通过、IllegalArgumentException）
 * 1002 / 400  DAG 校验失败（CyclicGraphException）
 * 1003 / 404  工作流 / 执行不存在（WorkflowNotFoundException）
 * 1004 / 409  非法状态 / 有执行记录的删除（IllegalStateException）
 * 2001 / 500  其它未预期异常
 * </pre>
 *
 * <p>响应体统一形状：{@code {"code": 1001, "message": "..."}}，前端按 code 做提示。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** Bean Validation 失败（@Valid 未通过）：取第一条校验消息返回。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse("参数校验失败");
        return body(HttpStatus.BAD_REQUEST, 1001, msg);
    }

    /** 参数/数据错误（IllegalArgumentException）：1001 / 400。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArg(IllegalArgumentException ex) {
        return body(HttpStatus.BAD_REQUEST, 1001, ex.getMessage());
    }

    /** DAG 校验失败（有环等）：1002 / 400。 */
    @ExceptionHandler(CyclicGraphException.class)
    public ResponseEntity<Map<String, Object>> handleCyclic(CyclicGraphException ex) {
        return body(HttpStatus.BAD_REQUEST, 1002, ex.getMessage());
    }

    /** 找不到：1003 / 404。 */
    @ExceptionHandler(WorkflowNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(WorkflowNotFoundException ex) {
        return body(HttpStatus.NOT_FOUND, 1003, ex.getMessage());
    }

    /** 状态冲突（有执行记录的删除等）：1004 / 409。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(IllegalStateException ex) {
        return body(HttpStatus.CONFLICT, 1004, ex.getMessage());
    }

    /** 兜底：其它未预期异常：2001 / 500，日志打全栈便于排查，但只回简短消息给前端。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception ex) {
        log.error("未预期异常", ex);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, 2001, "服务内部错误：" + ex.getMessage());
    }

    /** 拼统一响应体：{code, message}。 */
    private ResponseEntity<Map<String, Object>> body(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }
}
```

> ⚠️ **一个坑**：`@ExceptionHandler(Exception.class)` 是**兜底**，如果它抢在更具体的 handler 前面匹配，`IllegalArgumentException` 也会被它吃掉变成 500。Spring 的规则是**「同类异常选最具体的 handler」**，所以只要上面那些具体的 `@ExceptionHandler(X.class)` 存在，`Exception.class` 只会兜剩下的。放心。

### 6.3 本步验证

启动应用后（`mvn -o spring-boot:run`），用 curl 打几个必然出错的请求，看返回的 `code` 对不对：

```bash
# ① 名称为空 → 期望 400 / code 1001
curl -s -X POST http://localhost:9190/api/workflows \
  -H "Content-Type: application/json" \
  -d '{"name":"","nodes":[{"nodeKey":"start","nodeType":"START"}]}'

# ② 查一个不存在的 id → 期望 404 / code 1003
curl -s http://localhost:9190/api/workflows/999999
```

> 🤔 **自查题 10**：如果某个接口抛了 `NullPointerException`，前端会收到哪个 code？为什么？
> 🤔 **自查题 11**：`handleOther` 里把 `ex.getMessage()` 拼进响应返回给前端，有没有安全隐患？（提示：想想 SQL 异常消息里可能有什么）

---

## §7 端到端手测（把整条链路走一遍）

启动应用（确保本机 MySQL 3306 + `workflow_engine` 库已建），依次执行：

```bash
BASE=http://localhost:9190/api/workflows

# 1) 创建一张直线图 START → LLM → END（返回 id，假设是 1）
curl -s -X POST $BASE -H "Content-Type: application/json" -d '{
  "name": "我的第一张图",
  "description": "手测用",
  "nodes": [
    {"nodeKey":"start","name":"开始","nodeType":"START"},
    {"nodeKey":"llm_1","name":"总结","nodeType":"LLM",
     "config":"{\"model\":\"deepseek-chat\",\"promptTemplate\":\"总结：{{start}}\"}"},
    {"nodeKey":"end","name":"结束","nodeType":"END","config":"\"{{llm_1}}\""}
  ],
  "edges": [
    {"sourceNodeKey":"start","targetNodeKey":"llm_1"},
    {"sourceNodeKey":"llm_1","targetNodeKey":"end"}
  ]
}'
# 期望：{"id":1}

# 2) 列表
curl -s $BASE

# 3) 详情（含节点+连线，nodeKey 粒度）
curl -s $BASE/1

# 4) 发布（做 DAG 校验，合法则 200）
curl -s -X PUT "$BASE/1/status?status=PUBLISHED"

# 5) 改名
curl -s -X PUT "$BASE/1/name?name=改过的名字"

# 6) 跑一次（用执行接口验证图真能用）
curl -s -X POST http://localhost:9190/api/executions \
  -H "Content-Type: application/json" -d '{"workflowId":1,"input":{"query":"hi"}}'

# 7) 此时再删除 → 期望 409 / code 1004（已有执行记录）
curl -s -X DELETE $BASE/1
```

> 想验证「有环拒绝发布」：创建一张 A→B、B→A 的图，发布时应返回 `400 / code 1002`。

---

## §8 测试怎么写

### 8.1 `WorkflowServiceTest`（@SpringBootTest + 事务回滚）

**`src/test/java/com/workflow/engine/service/WorkflowServiceTest.java`**

```java
package com.workflow.engine.service;

import com.workflow.engine.dto.CreateWorkflowRequest;
import com.workflow.engine.dto.EdgeDTO;
import com.workflow.engine.dto.NodeDTO;
import com.workflow.engine.dto.WorkflowDetailVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WorkflowService} 集成测试。
 *
 * <p>用 {@code @Transactional}：每个测试方法跑完自动回滚，不污染数据库，也不需要手写清理。
 * （注意：这里没有异步线程，所以 @Transactional 回滚是安全的——跟 ExecutionServiceIntegrationTest
 * 那个异步场景不同，那个必须去掉事务手动清理。）
 */
@SpringBootTest
@Transactional
class WorkflowServiceTest {

    @Autowired
    private WorkflowService workflowService;

    /** 造一张 START → LLM → END 的直线图请求。 */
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
        assertThat(detail.definition().getStatus()).isEqualTo("DRAFT");
        assertThat(detail.nodes()).hasSize(3);
        assertThat(detail.nodes()).extracting(NodeDTO::nodeKey)
                .containsExactlyInAnyOrder("start", "llm_1", "end");
        assertThat(detail.edges()).hasSize(2);
    }

    @Test
    @DisplayName("发布合法直线图应成功")
    void publishValidGraph() {
        Long id = workflowService.create(straightLine());
        workflowService.updateStatus(id, "PUBLISHED");
        assertThat(workflowService.detail(id).definition().getStatus()).isEqualTo("PUBLISHED");
    }

    @Test
    @DisplayName("发布有环图应抛 CyclicGraphException")
    void publishCyclicGraphShouldFail() {
        // A → B → A 环
        CreateWorkflowRequest cyclic = new CreateWorkflowRequest(
                "有环图-" + System.nanoTime(), null,
                List.of(new NodeDTO("A", "A", "LLM", "{}", 0, 0),
                        new NodeDTO("B", "B", "LLM", "{}", 0, 0)),
                List.of(new EdgeDTO("A", "B", null),
                        new EdgeDTO("B", "A", null)));
        Long id = workflowService.create(cyclic);
        assertThatThrownBy(() -> workflowService.updateStatus(id, "PUBLISHED"))
                .isInstanceOf(com.workflow.engine.engine.CyclicGraphException.class);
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
        workflowService.delete(id);
        assertThat(workflowService.detail(id)).isNull();
    }
}
```

### 8.2 验收清单

```bash
# 1) 编译
mvn -q -o compile        # 期望 EXIT=0

# 2) 只跑本测试类
mvn -o test -Dtest=WorkflowServiceTest   # 期望 Tests run: 5, Failures 0, Errors 0

# 3) 全量
mvn -o test              # 期望原 101 + 新 5 = 106，全绿
```

> 🤔 **自查题 12**：`publishCyclicGraphShouldFail` 里为什么要先 `create` 一张有环图、再在 `updateStatus` 断言抛异常？如果 `create` 时就校验 DAG，这个测试还能这么写吗？（回顾 §0.3「为什么创建不卡 DAG」）

---

## §9 学习要点总结（面试也能讲）

1. **DTO vs 实体**：实体是表的镜像（带 id/version/时间戳），DTO 是接口契约（输入消毒 + 输出裁剪）。直接拿实体接参等于把 `id`/`version` 交给前端摆布。
2. **`@Transactional` 的边界**：多表写入必须同生共死；但**异步线程里的操作不在这个事务里**（这是 08 M2-B 落库测试踩过的坑）。
3. **nodeKey→id 翻译**：前端在「还没入库」时只能用业务键（nodeKey）指代节点；入库后服务端建 `Map` 把业务键翻成自增 id。凡「前端先描述、后端再落库」的场景都有这个翻译层。
4. **创建宽松、发布严格**：草稿允许结构不完整（好迭代），发布才要求 DAG 合法（能跑）。`status` 字段就是这两态的分界。
5. **复用现成算法**：发布校验直接调 `TopologicalSorter.sort`，不自己写 DFS。**发布用的校验规则必须和执行用的排序规则是同一套**，否则会出现「发布通过了但执行排不出序」的诡异 bug。
6. **`@RestControllerAdvice` 是错误码的单一真源**：所有异常→HTTP 状态→业务 code 的映射集中在一处，才不会各接口各说各话。
7. **HTTP 语义**：200 查成功、201 创建成功、204 删除成功无内容、400 参数错、404 找不到、409 状态冲突。用对状态码，前端和网关（重试/告警）才好判断。

---

## §10 变更边界速查表

| 你可能会想改…… | 应该改哪 | 不该改哪 |
|---|---|---|
| 增加节点字段 | `NodeDTO` + `WorkflowNode` 实体 + `create` 里的 set | 别在 Controller 里加 |
| 改 DAG 校验规则 | `TopologicalSorter`（全项目唯一真源） | 别在 `WorkflowServiceImpl` 里另写一套 |
| 新增错误码 | `GlobalExceptionHandler` + `docs/04 LLD §4.4` | 别在 Controller 里 try-catch 硬编码 |
| 改「删除」的判重条件 | `WorkflowServiceImpl.delete` | 别在 Controller 里判 |
| 发布状态机（DRAFT→PUBLISHED→ARCHIVED） | `updateStatus` 里的分支 | — |

---

## ✅ 自查题参考答案（先自己答，再对）

**1. `EdgeDTO` 用 sourceNodeKey 而不是 sourceNodeId？**
因为**创建时节点还没入库，前端拿不到数据库自增 id**，只知道它自己定义的 nodeKey。用 id 会导致前端无法表达连线。Service 层插完节点拿到 id 后再翻译。

**2. nodes 加 `@NotEmpty`，edges 不加？**
一张图至少要有 1 个节点才算「图」；而连线可以为 0（用户可能只放了一个节点还没连，属于合法草稿）。所以 nodes 非空、edges 允许空。

**3. 详情复用 NodeDTO 的好处/代价？**
好处：**创建入参和详情响应字段对称**，前端「存进去什么、取出来就是什么」，改图时不用做 id↔key 二次翻译，代码简单。代价：NodeDTO 是为「创建」设计的，如果详情将来要额外带节点的运行时信息（如最近一次执行状态），NodeDTO 不够用，得另立 VO 或用组合。

**4. detail 返回 null 还是抛异常？**
返回 null → 把「怎么表达 404」的决定权留给 Controller（它知道自己是 HTTP 层）。直接抛 `IllegalArgumentException` → 把 HTTP 语义（400）绑死进了 Service，Service 就不纯粹了。**Service 只表达业务事实（查不到），HTTP 语义由 Controller/Advice 表达**。

**5. 先插节点还是先插边？**
必须先插节点。因为边表存的是 `sourceNodeId`/`targetNodeId`（节点自增 id），**节点的 id 是插入后才由数据库生成的**。先插边根本拿不到 id，无法填。所以要「插节点 → 收集 id → 再插边」。

**6. selectCount 判 vs 靠外键报错？**
靠外键约束报错：需要边表/执行表真有外键 + 数据库抛出的是一坨英文 SQL 异常，前端拿到的是 500 + 天书。`selectCount` 主动判：能在删之前就给出「已有 N 条执行记录，不能删」的友好中文提示并返回 409。**主动检查比被动报错体验好得多**。

**7. edgePairs 里 null 的来源？**
如果数据库里那条边的 `sourceNodeId` 指向一个**已不存在的节点**（脏数据 / 孤儿边），`idToKey.get(...)` 返回 null，于是 edgePairs 里出现 `[null, xxx]`。`TopologicalSorter.sort` 会抛 `IllegalArgumentException("边引用了不存在的节点")`——不会静默算错，会明确报错。

**8. 201 和 204？**
201 Created = 「资源被你创建成功了」，规范上还应带 `Location` 头指向新资源。204 No Content = 「操作成功但没有响应体」——删除成功后就没什么可返回的，所以 204。

**9. @RequestParam 改单字段的好处/代价？**
好处：简单、不用写请求体 schema、curl 一行就能测、语义清晰（就改这一个字段）。代价：值会在 URL 里出现（长文本/敏感值不适合）、特殊字符要 URL 编码、无法一次改多字段。

**10. NPE 走哪个 code？**
走兜底 `@ExceptionHandler(Exception.class)` → **2001 / 500**。因为 NPE 没有任何更具体的 handler 匹配它，只能落到 `Exception.class`。500 是合理的：NPE 通常意味着代码 bug / 未预期状态。

**11. 把 ex.getMessage 返回前端有隐患吗？**
有。数据库异常的消息里可能带 **SQL 语句、表名、字段名、甚至连接串片段**，等于向攻击者泄露内部结构。生产上 `handleOther` 应返回**通用文案**（如「服务内部错误」），把 `getMessage()` 只写进服务端日志。本文为了学习直观保留了 `ex.getMessage()`，**上线前必须去掉**。

**12. 有环图测试为什么先 create 再 updateStatus？**
因为**创建不校验 DAG**（§0.3），所以要先把「有环图」存进去（这是允许的草稿），再在**发布**那一步断言它被拒绝。如果创建就校验，那 `create(cyclic)` 这一行自己就会抛异常，测试写法要改成断言 `create` 抛错——那就测不到「发布校验」这个点了。

---

## 附录 · 版本记录

| 版本 | 日期 | 变更 |
|---|---|---|
| v1.0 | 2026-11-04 | 初版：M4 定义管理 CRUD 手把手（DTO / Service / Controller / 全局异常 / 端到端手测 / 测试），含 12 道自查题与参考答案 |
