package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import lombok.extern.slf4j.Slf4j;

import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * DAG 调度器 —— 按拓扑分层依次执行节点，任一步失败立即中断整条工作流。
 *
 * <p><b>它在整条链路里的位置</b>：
 * <pre>
 *   TopologicalSorter（分层）→ DagScheduler（按层推进）→ NodeExecutor（干活）
 *           已完成 TODO 14          本类 TODO 18              TODO 19
 * </pre>
 *
 * <p><b>本类怎么用</b>（调用方视角）：
 * <pre>{@code
 * List<WorkflowNode> nodes = ...;                     // 从数据库读出来的节点
 * List<WorkflowEdge> edges = ...;                     // 从数据库读出来的边
 * ExecutionContext ctx = new ExecutionContext(input); // 全局输入
 * DagScheduler scheduler = new DagScheduler(executors);
 * NodeStatus finalStatus = scheduler.schedule(nodes, edges, ctx);
 * }</pre>
 *
 * <p><b>M1 的实现范围（有意收窄）</b>：
 * <table>
 *   <tr><th>本 TODO 做</th><th>不做，留给谁</th></tr>
 *   <tr><td>层间串行 + 层内串行</td><td>层内并行 → M2-A（里程碑文档 08）</td></tr>
 *   <tr><td>快速失败 + 剩余节点标 CANCELLED</td><td>超时 30s / 重试退避 → M3-A</td></tr>
 *   <tr><td>状态跃迁（经状态机）</td><td>SSE 事件推送 → M2-B</td></tr>
 *   <tr><td>上下文写入（供下游 render）</td><td>执行记录落库 → TODO 20（service 层）</td></tr>
 * </table>
 * <b>为什么层内先串行</b>：M1 的 DoD 是「直线图 START→LLM→END 端到端跑通」，
 * 直线图每层只有一个节点，<b>并行根本触发不了、也就验证不了</b>。
 * 先写没法验证的代码等于给自己埋坑 —— 等 M2 有菱形图的测试用例（TC-PAR-01）时再改并行，
 * 那时是「改一处 + 有测试兜着」，比现在盲写安全得多。
 *
 * <p><b>为什么不设计成静态工具类</b>（对比 {@link ExecutionStateMachine}）：
 * 它<b>有状态</b> —— 持有执行器注册表；而注册表的内容依赖 Spring 容器注入的实现类。
 * 静态类没法参与依赖注入，也没法在测试里替换成假的执行器（那样测试就会真的去调 LLM）。
 */

@Slf4j
public class DagScheduler {

    /** 执行器注册表：节点类型 → 该类型的执行器。构造完成后不再变更，语义上只读。 */
    private final Map<NodeType, NodeExecutor> registry;
    private final ExecutorService nodePool;

    /**
     * 构造器：从一组执行器建出注册表。
     *
     * @param executors 所有可用的执行器；Spring 注入 {@code List<NodeExecutor>} 时会自动收集全部实现类
     * @param nodePool
     * @throws IllegalArgumentException 列表为空、含 null 元素、元素 type() 为 null、或同一类型重复注册
     */
    public DagScheduler(List<NodeExecutor> executors, ExecutorService nodePool) {

        // ===== 第 1 步：校验入参非空 =====
        // 空列表必须现在拦。放过去的话后果是：应用能正常启动，
        // 等用户点「执行」才报「找不到执行器」，排查成本高得多。
        // 这类「配置错误尽早在启动时暴露」的做法叫 fail-fast。
        if (executors == null || executors.isEmpty()) {
            throw new IllegalArgumentException("执行器列表不能为空：至少需要一个 NodeExecutor 实现");
        }

        // ===== 第 2 步：逐个注册 =====
        // 为什么用 HashMap 而不是 EnumMap：EnumMap 的 key 不能为 null，
        // 而 executor.type() 可能是 null（实现类写错时）。用 HashMap 能让我们的
        // null 检查先跑，报出「type() 返回 null」这种指向明确的错误，
        // 而不是 EnumMap 内部抛出的、看不出所以然的 NPE。
        // 代价是失去 EnumMap 的性能优势 —— 但注册表只在启动时构建一次、之后只读，
        // 这点性能差异无关紧要；可读的错误信息更值钱。
        final Map<NodeType, NodeExecutor> built = new java.util.HashMap<>();

        for (NodeExecutor executor : executors) {
            if (executor == null) {
                throw new IllegalArgumentException("执行器列表中包含 null 元素");
            }

            NodeType type = executor.type();
            if (type == null) {
                throw new IllegalArgumentException(
                        "执行器 " + executor.getClass().getName() + " 的 type() 返回 null，无法注册");
            }

            // 同一类型重复注册 = 两个执行器抢同一个类型，行为取决于谁后注册，属于隐蔽 bug。
            // 直接抛异常，强制调用方解决冲突。
            NodeExecutor previous = built.putIfAbsent(type, executor);
            if (previous != null) {
                throw new IllegalArgumentException(
                        "节点类型 " + type + " 注册了多个执行器："
                                + previous.getClass().getName() + " 与 " + executor.getClass().getName());
            }
        }

        // 用 putIfAbsent 而不是 containsKey + put：一次哈希查找完成，少一次遍历。
        // putIfAbsent 返回「原有的值」，为 null 说明是首次注册 —— 这是 Java 8+ 的惯用写法。
        this.registry = Map.copyOf(built);
        this.nodePool = nodePool;
    }

    /**
     * 调度执行：按拓扑分层依次跑完所有节点。
     *
     * @param nodes 节点全集。必须显式传入而不能只靠 edges 推导，否则孤立节点（没有任何边相连）会漏掉
     * @param edges 边全集，约定 {@code sourceNodeId → targetNodeId} 表示「前者执行完才轮到后者」
     * @param ctx   执行上下文；全局输入已放入，节点输出会写进来供下游节点 render
     * @return 工作流终态：全部成功返回 {@link NodeStatus#SUCCESS}；任一节点失败返回 {@link NodeStatus#FAILED}
     * @throws IllegalArgumentException 参数为 null、边引用了不存在的节点、或某节点类型没有注册执行器
     * @throws CyclicGraphException     图中有环（由 {@link TopologicalSorter} 抛出）
     * <p><b>注意：节点执行失败不抛异常，而是返回 {@link NodeStatus#FAILED}</b>。
     * 这是刻意的设计 —— 调用方（service 层）拿到的是「工作流跑完了，结果是失败」，
     * 它需要照常走「写执行记录、推送 SSE 结束事件」的收尾流程。若这里抛异常，
     * 调用方就得用 try/catch 表达一个<b>正常业务流程</b>，而且极易漏掉收尾动作。
     * 真正「调用方用错了」的错误（参数为空、图不合法）才抛异常。
     */
    public NodeStatus schedule(List<WorkflowNode> nodes, List<WorkflowEdge> edges, ExecutionContext ctx) {
        return schedule(nodes,edges,ctx,ExecutionListener.NOOP);
    }

    public NodeStatus schedule(List<WorkflowNode> nodes, List<WorkflowEdge> edges, ExecutionContext ctx, ExecutionListener listener) {
        // ===== 第 1 步：参数校验 =====
        // 三个都不能为 null。edges 允许空列表（表示节点之间没有依赖，全部在同一层）。
        if (nodes == null) {
            throw new IllegalArgumentException("nodes 不能为 null");
        }
        if (edges == null) {
            throw new IllegalArgumentException("edges 不能为 null（无依赖时传空列表）");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("ctx 不能为 null");
        }


        ExecutionListener effective = (listener == null) ? ExecutionListener.NOOP : listener;

        // ===== 第 2 步：nodes 拆成三样 =====
        // ⚠️ 三个 Map 的 key 全部用 nodeKey（业务键），不是 nodeType（类型）！
        //    nodeType 只表示「这是什么类型的节点」，同一个工作流里多个 LLM 节点的 nodeType
        //    完全相同（都是 "LLM"）—— 用它作 key 会让后面的节点覆盖前面的。
        //    nodeKey 才是每个节点唯一的业务标识（start / llm_1 / end）。
        List<String> nodeKeys = new ArrayList<>(nodes.size());
        Map<String, WorkflowNode> nodeByKey = new HashMap<>();
        Map<Long, String> idToKey = new HashMap<>();   // 主键 → 业务键，用于翻译边表

        for (WorkflowNode node : nodes) {
            String key = node.getNodeKey();
            nodeKeys.add(key);
            nodeByKey.put(key, node);
            idToKey.put(node.getId(), key);
        }

        // ===== 第 3 步：edges 翻译成 List<String[]> =====
        // 边表存的是两端的主键（Long），而分层算法和 runNode 都用 nodeKey（String），
        // 所以必须用 idToKey 翻译一次，否则两边对不上。
        List<String[]> edgePairs = new ArrayList<>(edges.size());
        for (WorkflowEdge edge : edges) {
            String sourceKey = idToKey.get(edge.getSourceNodeId());
            String targetKey = idToKey.get(edge.getTargetNodeId());
            // 边的某一端找不到对应节点 = 数据不一致（比如边指向了已删除的节点）。
            // 早报错比让分层算法输出错误结果好 —— 后者更难排查。
            if (sourceKey == null || targetKey == null) {
                throw new IllegalArgumentException(
                        "边引用了不存在的节点：sourceNodeId=" + edge.getSourceNodeId()
                                + ", targetNodeId=" + edge.getTargetNodeId());
            }
            edgePairs.add(new String[]{sourceKey, targetKey});
        }

        // ===== 第 4 步：拓扑分层 =====
        // 入参是「节点全集 + 边全集」，输出是 List<List<String>>：外层是层序，内层是该层的节点。
        List<List<String>> levels = TopologicalSorter.sort(nodeKeys, edgePairs);

        // ===== 第 5 步：前置校验 —— 每个节点都得有执行器 =====
        // ⚠️ 这一步必须在「开始执行」之前，不能等到 runNode 里查不到才抛。原因：
        //   ① 这是配置错误（该类型没写执行器 / Bean 没扫描到），不是「运行时节点失败」。
        //      配置错误应该在工作流还没动任何节点时就报出来，而不是跑了前 3 个节点才炸在第 4 个。
        //   ② 若放到 runNode 里抛，那个节点当时还是 PENDING，会永久停在 PENDING
        //      —— 既不会被标 FAILED（异常在 transfer(RUNNING) 之前），也不在 remaining 里
        //      （processed 已自增、它自己不在 subList 中）。库里留 PENDING 违反 FR-EXE-10，
        //      前端进度条会永远卡住。提前校验可以彻底避免这个状态黑洞。
        // 这里直接抛 IllegalArgumentException（而非 NodeExecutionException）：
        // 语义上它与「nodes 为 null」「边引用不存在的节点」同类 —— 都是调用方给的图不合法，
        // 不是「执行过程中出的错」，所以不该被 schedule 的快速失败逻辑吞掉、转成一个 FAILED 返回值。
        for (WorkflowNode node : nodes) {
            NodeType type = NodeType.valueOf(node.getNodeType());
            if (!registry.containsKey(type)) {
                throw new IllegalArgumentException(
                        "节点 [" + node.getNodeKey() + "] 的类型 " + type + " 没有注册执行器");
            }
        }

        // ===== 第 5.5 步：建立「按源节点分组的出边表」，供条件路由使用 =====
        // 拓扑排序只需要 (source,target) 二元关系，用不到 sourcePort；
        // 但条件路由要靠 sourcePort 判断「这条边属于 true 分支还是 false 分支」，
        // 所以按「源节点 key」把出边归组，某个 CONDITION 节点跑完后直接查它这一组出边即可。
        Map<String, List<WorkflowEdge>> outEdgesByKey = new HashMap<>();
        for (WorkflowEdge edge : edges) {
            String sourceKey = idToKey.get(edge.getSourceNodeId());
            if (sourceKey == null) {
                continue; // 第 3 步已校验两端可翻译，这里纯防御
            }
            outEdgesByKey.computeIfAbsent(sourceKey, k -> new ArrayList<>()).add(edge);
        }

        // 把分层结果展平成一份，供「算剩余未执行节点」用。
        // 用展平表 + 全局计数器，比用 (i, j) 双层下标清晰得多 —— 后者在跨层时极易算错.
        List<String> all = levels.stream().flatMap(List::stream).toList();
//        int processed = 0;

        java.util.Set<String> finished =java.util.Collections.synchronizedSet(new java.util.HashSet<>());

        // 条件分支未命中的节点集合（含其全部下游后裔）。这些节点永远不会被执行，最终标 SKIPPED。
        // 用 LinkedHashSet 保留插入顺序，排查时阅读友好。
        java.util.Set<String> skipped = new LinkedHashSet<>();

        // ===== 第 6 步：逐层推进 + 快速失败 + 条件路由 =====
        try {
            for (List<String> level : levels) {
//                for (String nodeKey : level) {
//                    // 计数器在调用前自增：runNode 抛异常时 processed 恰好指向「失败的那个 + 1」，
//                    // 也就是「已经处理过的个数」，从 all 里切掉这些就是「还没跑的」。
//                    processed++;
//                    runNode(nodeByKey.get(nodeKey), ctx,effective);
//                }

                // 本层要真正执行的节点：排除已判定「条件未命中」而跳过的节点。
                // 为什么不把 skipped 节点也 submit 进去再由 runNode 内部判断：
                //   ① submit 了就要占线程、白跑一次；
                //   ② 更关键——runNode 会执行 executor.execute()，而条件未命中的节点
                //      本该「根本没轮到」，让它执行等于违背条件分支语义（下行本不该发生的 LLM 调用）。
                List<String> runnable = new ArrayList<>(level.size());
                for (String nodeKey : level) {
                    if (skipped.contains(nodeKey)) {
                        continue;
                    }
                    runnable.add(nodeKey);
                }

                List<Future<?>> futures = new ArrayList<>(runnable.size());

                for (String nodeKey : runnable) {
                    WorkflowNode node = nodeByKey.get(nodeKey);
                    futures.add(nodePool.submit(() -> {
                        if (ctx.isCancelled()){
                            throw new CancellationRequestedException("执行已被取消，跳过节点:"+nodeKey);
                        }
                        runNode(node,ctx,effective);
                        finished.add(nodeKey);
                    }));

                }
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        // 取消请求：直接抛出去，让外层 catch 收尾为 CANCELLED（不能包成 NodeExecutionException，
                        // 否则会被当成普通失败 → 返回 FAILED）。
                        if (cause instanceof CancellationRequestedException cre) {
                            throw cre;
                        }
                        if (cause instanceof NodeExecutionException nee) {
                            throw nee;
                        }
                        throw new NodeExecutionException(null,"并行执行节点时发生未预期异常",cause);
                    }catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new NodeExecutionException(null,"等待并行节点完成时被中断",e);
                    }
                }

                // ===== 第 6.5 步：本层执行完毕后，解析条件分支，把「未命中分支」及其下游标 SKIPPED =====
                // 为什么要放在「整层执行完之后」而不是 submit 之前：
                //   条件节点的输出只有等它自己跑完才知道（"true"/"false"），在此之前无法判断该走哪条边。
                //   又因为条件节点的所有出边的目标必然在「更后面的层」（拓扑序保证源点在目标点之前），
                //   所以在本层结束后统一计算跳过的后裔，它们一定还没被执行，可以安全地标 SKIPPED。
                resolveConditionalSkips(level, nodeByKey, outEdgesByKey, idToKey, ctx, effective, skipped);
            }
            // 正常结束也要把「条件未命中」的节点落成 SKIPPED，否则它们会永远停在 PENDING。
            markSkipped(skipped, effective);
            return NodeStatus.SUCCESS;

        }catch (CancellationRequestedException cre) {
            List<String> remaining = all.stream()
                    .filter(k -> !finished.contains(k))
                    .filter(k -> !skipped.contains(k))   // 已判定跳过的节点不该再标 CANCELLED（它们会标 SKIPPED）
                    .toList();
            cancelRemaining(remaining,ctx,effective);
            markSkipped(skipped, effective);  // 把「条件未命中」的节点真正落成 SKIPPED
            return NodeStatus.CANCELLED;
        }
        catch (NodeExecutionException e) {
            // 快速失败：中断整条工作流，把「还没轮到」的节点统一标 CANCELLED（不是 FAILED）。
            // 注意 subList 是左闭右开：all.subList(processed, all.size()) 拿到 processed 之后的全部。
//            List<String> remaining = all.subList(processed, all.size());
//            cancelRemaining(remaining, ctx,effective);

            String failedKey = e.getNodeKey();
            List<String> remaining = all.stream()
                    .filter(k -> !finished.contains(k))
                    .filter(k -> !skipped.contains(k))   // 条件未命中的节点标 SKIPPED，不掺进 CANCELLED
                    .filter(k -> !k.equals(failedKey))
                    .toList();
            cancelRemaining(remaining,ctx,effective);
            markSkipped(skipped, effective);
            return NodeStatus.FAILED;
        }
    }

    /**
     * 解析本层刚执行完的 CONDITION 节点，把「未命中分支」的出口节点及其全部下游后裔登记进 skipped。
     *
     * <p><b>条件路由规则</b>（LLD §3.1）：
     * CONDITION 节点有 {@code true}/{@code false} 两个出口，边的 {@code sourcePort} 标明它属于哪个出口。
     * 节点执行后输出的字符串（"true"/"false"）决定走哪一侧：只有 {@code sourcePort} 与该输出
     * 相等的那些出边「接通」，其余出边的目标节点及其后裔全部跳过。
     *
     * <p><b>为什么用「输出字符串 vs sourcePort 字符串」直接比较</b>：
     * 条件执行器被约定只输出 "true"/"false"，端口名也是 "true"/"false"，字符串等值判断最直接、
     * 无需解析成布尔。若 sourcePort 为 null（普通连线，非条件分支），这条边永远「接通」，不参与跳过判定。
     *
     * @param level          本层节点 key（只关心其中已执行成功的 CONDITION 节点）
     * @param nodeByKey      key→节点
     * @param outEdgesByKey  源 key→该节点的全部出边
     * @param idToKey        主键→业务 key（把边的 target id 翻回 key）
     * @param ctx            执行上下文（读条件节点输出）
     * @param listener       监听器（本方法不直接通知，只登记 skipped）
     * @param skipped        跳过集合（会被就地追加，含递归后裔）
     */
    private void resolveConditionalSkips(List<String> level,
                                         Map<String, WorkflowNode> nodeByKey,
                                         Map<String, List<WorkflowEdge>> outEdgesByKey,
                                         Map<Long, String> idToKey,
                                         ExecutionContext ctx,
                                         ExecutionListener listener,
                                         java.util.Set<String> skipped) {
        for (String nodeKey : level) {
            WorkflowNode node = nodeByKey.get(nodeKey);
            if (node == null || !NodeType.CONDITION.name().equals(node.getNodeType())) {
                continue; // 只处理条件节点
            }
            // 条件节点的输出即分支值（"true"/"false"）；节点没成功执行则无输出，无从路由
            NodeResult result = ctx.getOutput(nodeKey);
            if (result == null || result.output() == null) {
                continue;
            }
            String branch = result.output().trim();

            List<WorkflowEdge> outs = outEdgesByKey.get(nodeKey);
            if (outs == null) {
                continue;
            }
            for (WorkflowEdge edge : outs) {
                String port = edge.getSourcePort();
                // 普通连线（port 为 null）永远接通；条件边只有在 port 与分支值相等时才接通
                if (port == null) {
                    continue;
                }
                if (port.equals(branch)) {
                    continue; // 命中分支，正常放行
                }
                // 未命中：该边目标及其全部下游后裔都跳过
                String targetKey = idToKey.get(edge.getTargetNodeId());
                if (targetKey != null) {
                    collectDescendants(targetKey, outEdgesByKey, idToKey, skipped);
                }
            }
        }
    }

    /**
     * 把一个节点及其全部下游后裔递归登记进 skipped（深度优先）。
     *
     * @param key            起点节点 key
     * @param outEdgesByKey  源 key→出边
     * @param idToKey        主键→业务 key
     * @param skipped        跳过集合（就地追加，set 自带去重防环）
     */
    private void collectDescendants(String key,
                                    Map<String, List<WorkflowEdge>> outEdgesByKey,
                                    Map<Long, String> idToKey,
                                    java.util.Set<String> skipped) {
        if (!skipped.add(key)) {
            return; // 已经在集合里 = 已处理过，避免环上死递归
        }
        List<WorkflowEdge> outs = outEdgesByKey.get(key);
        if (outs == null) {
            return;
        }
        for (WorkflowEdge edge : outs) {
            String targetKey = idToKey.get(edge.getTargetNodeId());
            if (targetKey != null) {
                collectDescendants(targetKey, outEdgesByKey, idToKey, skipped);
            }
        }
    }

    /**
     * 把 skipped 集合里的节点真正落成 {@link NodeStatus#SKIPPED}（PENDING→SKIPPED + 通知监听器）。
     *
     * <p>只处理「从未执行过」的节点（它们是 PENDING）；若某节点已执行（理论上不该出现在 skipped 里），
     * 状态机 transfer 会拒绝并抛出，把代码 bug 暴露出来。
     *
     * @param skipped  待落库的跳过集合
     * @param listener 监听器
     */
    private void markSkipped(java.util.Set<String> skipped, ExecutionListener listener) {
        for (String nodeKey : skipped) {
            ExecutionStateMachine.transfer(NodeStatus.PENDING, NodeStatus.SKIPPED);
            notifyNodeFinish(listener, nodeKey, NodeStatus.SKIPPED, null, "条件分支未命中，本节点被跳过");
        }
    }

    /**
     * 执行单个节点（五步）。失败时抛 {@link NodeExecutionException}，由 {@link #schedule} 统一处理。
     *
     * @param node 要执行的节点实体（含 nodeType 字符串与 config JSON）
     * @param ctx  执行上下文
     * @throws NodeExecutionException 节点执行失败
     */
    private void runNode(WorkflowNode node, ExecutionContext ctx,ExecutionListener listener) {
        String nodeKey = node.getNodeKey();

        // ===== 第 0 步：断点续跑 —— 已预填输出的节点直接复用、不重执行 =====
        // rerun/retry 时，service 层会把「历史执行里已 SUCCESS 的节点输出」预先 putOutput 进 ctx。
        // 这里进方法先查：只要 ctx 里已有该 nodeKey 的输出，就说明「这次不必真的跑它」——
        // 直接走一遍状态机 PENDING→RUNNING→SUCCESS 与通知，跳过 executor.execute()，实现只重跑后半段。
        // 未预填输出的节点（失败的、被取消的）在 ctx 里查不到，照常往下走真正的执行逻辑。
        NodeResult reused = ctx.getOutput(nodeKey);
        if (reused != null) {
            ExecutionStateMachine.transfer(NodeStatus.PENDING, NodeStatus.RUNNING);
            notifyNodeStart(listener, nodeKey);
            ExecutionStateMachine.transfer(NodeStatus.RUNNING, NodeStatus.SUCCESS);
            notifyNodeFinish(listener, nodeKey, NodeStatus.SUCCESS, reused.output(), null);
            log.debug("断点续跑：节点 [{}] 复用已有输出，跳过重新执行", nodeKey);
            return;
        }

        // ===== 第 1 步：节点类型字符串 → 枚举 =====
        // 实体里存的是 String（对应数据库 VARCHAR），到这里才转枚举。
        // 好处：库里若存在不认识的类型（脏数据），异常就在这一行抛出，位置指向明确。
        NodeType type = NodeType.valueOf(node.getNodeType());

        // ===== 第 2 步：查执行器 =====
        NodeExecutor executor = registry.get(type);
        if (executor == null) {
            // 正常流程下这里不可达 —— schedule 第 5 步已对全部节点做过「有无执行器」的前置校验。
            // 保留这个分支作为防御：万一将来有人绕过 schedule 直接调 runNode（比如重构时改错了），
            // 也必须立刻炸出来，而不是 NPE 在下面 execute() 那行。
            // 用 IllegalStateException 而非 NodeExecutionException：语义是「代码/调用顺序出错」，
            // 不是「这个节点执行失败了」—— 后者的语义会误导排查方向。
            throw new IllegalStateException(
                    "内部错误：节点 [" + nodeKey + "] 的类型 " + type + " 没有执行器，前置校验应已拦截");
        }

        // ===== 第 3 步：PENDING → RUNNING =====
        // ⚠️ 这一步必须放在 try 之外，这是本方法最容易踩的坑：
        // 若放进 try 内，一旦后面的 transfer(SUCCESS) 自己抛异常，catch 会接着调 transfer(FAILED)，
        // 而节点此时已是终态 SUCCESS → 抛出「非法跃迁 SUCCESS→FAILED」，
        // 把真正的故障覆盖掉，排查时看到的是非法跃迁而不是原始错误。
        ExecutionStateMachine.transfer(NodeStatus.PENDING, NodeStatus.RUNNING);
        notifyNodeStart(listener, nodeKey);



        try {
            // ===== 第 4 步：渲染模板 → 执行 → 写上下文 =====
            // M1 简化：把 config 整个字符串当模板渲染（START/END 的 config 为 null，
            // 而 ctx.render(null) 内部按空串处理）。
            // TODO 20 接 service 层时改为解析 JSON、按节点类型取对应字段
            //（LLM 取 promptTemplate，HTTP 取 bodyTemplate，见 LLD §2.4）。
            String input = ctx.render(node.getConfig());

            // AGENT 节点需要知道自己身处哪次执行、哪个节点，才能把 ReAct 单步过程推成
            // SSE AGENT_STEP 事件。NodeExecutor.execute 只收到一个字符串，拿不到执行上下文，
            // 所以这里在渲染后的 config 里补两个「内部定位字段」_executionId / _nodeKey。
            // 没有绑定 executionId（单测/手工调度）时跳过，Agent 仍能正常执行，只是不推 SSE。
            if (type == NodeType.AGENT && ctx.getExecutionId() != null) {
                input = injectAgentLocator(input, ctx.getExecutionId(), nodeKey);
            }

            NodeResult result = executor.execute(input);

            // 执行器返回失败结果（而非抛异常）时，统一在这里转成异常。
            // 目的：让「节点失败」只有一条出口（异常），schedule 的失败处理逻辑才干净。
            if (!result.isSuccess()) {
                throw new NodeExecutionException(nodeKey, result.errorMessage(), null);
            }

            // 写入上下文，供下游节点的 {{nodeKey}} 引用。
            // 必须放在 transfer(SUCCESS) 之前 —— 顺序反了的话，SUCCESS 已经写进库、
            // 但上下文还没有这个节点的输出，下游 render 会抛 MissingReferenceException，
            // 造成「上游说成功、下游说找不到」的矛盾状态。
            ctx.putOutput(nodeKey, result);

            // ===== 第 5 步：RUNNING → SUCCESS =====
            ExecutionStateMachine.transfer(NodeStatus.RUNNING, NodeStatus.SUCCESS);
            notifyNodeFinish(listener, nodeKey, NodeStatus.SUCCESS, result.output(), null);


        } catch (NodeExecutionException e) {
            // 已知失败（执行器报错 / 抛了 NodeExecutionException）：标 FAILED 后原样向上抛，
            // 不包装 —— 再包一层只会让堆栈更长、更难读。
            ExecutionStateMachine.transfer(NodeStatus.RUNNING, NodeStatus.FAILED);
            notifyNodeFinish(listener, nodeKey, NodeStatus.FAILED, null, e.getMessage());

            throw e;

        } catch (Exception e) {
            // 兜底：渲染失败（MissingReferenceException）、执行器抛出的未知运行时异常
            // （比如 LLM 客户端的网络异常）都在这里。
            // 必须包装成 NodeExecutionException：schedule 只认这一种异常，
            // 不在这里转换的话，未受检异常会直接穿透 schedule，导致剩余节点没被标 CANCELLED。
            ExecutionStateMachine.transfer(NodeStatus.RUNNING, NodeStatus.FAILED);
            notifyNodeFinish(listener, nodeKey, NodeStatus.FAILED, null, e.getMessage());

            throw new NodeExecutionException(nodeKey, e.getMessage(), e);
        }
    }

    /**
     * 给 AGENT 节点的 config 注入两个内部定位字段：{@code _executionId} 与 {@code _nodeKey}。
     *
     * <p>为什么用「字符串拼接」而不是 ObjectMapper：这里只需在一个 JSON 对象里加两个标量字段，
     * 而 DagScheduler 是全图调度器，不该为这点小事引入对 Jackson 的依赖。
     * 做法：若 config 是 {@code {...}} 形态（trim 后首尾是花括号），把两个字段塞到第一个 {@code {}}
     * 后；否则（非对象 / 空串）包成一个新对象，goal 放在 {@code _rawConfig} 里兜底，
     * 保证 AgentExecutor 仍能 readsTree 解析。
     *
     * <p>渲染后的 config 里可能含用户填的 goal 文本，其中若带引号/换行，直接拼会破坏 JSON——
     * 所以对 nodeKey 做最小转义（nodeKey 由系统生成，通常是安全标识符），executionId 是数字无需转义。
     */
    private String injectAgentLocator(String renderedConfig, Long executionId, String nodeKey) {
        String extra = ",\"_executionId\":" + executionId
                + ",\"_nodeKey\":\"" + escapeJsonString(nodeKey) + "\"";
        String trimmed = renderedConfig == null ? "" : renderedConfig.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            // 在最后一个 } 之前插入两个字段；空对象 {} 时去掉多余的逗号
            int insertAt = trimmed.lastIndexOf('}');
            String head = trimmed.substring(0, insertAt);
            if (head.trim().equals("{")) {
                return "{" + extra.substring(1) + "}";  // {} → {"_executionId":..,"_nodeKey":..}
            }
            return head + extra + "}";
        }
        // 非 JSON 对象：整体包一层，原文放入 _rawConfig 兜底
        return "{\"_rawConfig\":\"" + escapeJsonString(trimmed) + "\"" + extra + "}";
    }

    /** 最小 JSON 字符串转义：仅处理引号、反斜杠与常见控制字符。 */
    private String escapeJsonString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 快速失败后，把尚未执行的节点统一标为 {@link NodeStatus#CANCELLED}。
     *
     * <p><b>为什么是 CANCELLED 而不是 FAILED</b>：
     * SRS FR-EXE-07 要求「失败即中断整条路径」，FR-EXE-10 要求未执行节点标 CANCELLED。
     * 语义必须区分：FAILED = 「试过了但没成功」，CANCELLED = 「根本没轮到」。
     * 混在一起的后果是——断点续跑（v1.1 Backlog）会去「重试」这些本来没问题的节点。
     *
     * <p><b>为什么不能留 PENDING</b>：库里留 PENDING 看起来像「还在排队」，
     * 但这条执行实际上已经结束了，状态自相矛盾，前端进度条会永远停在中间。
     *
     * <p><b>设计决策：这里不 catch {@link IllegalStateTransitionException}</b>。
     * 理由：调用方（{@code schedule}）传入的必然是「尚未执行」的节点，
     * 它们的状态一定是 PENDING。若 transfer(PENDING, CANCELLED) 抛出非法跃迁异常，
     * 说明<b>调用方传错了列表</b>（混入了已执行节点）—— 这是代码 bug，
     * 应该让它立刻炸出来，而不是 catch 住继续跑完、把 bug 藏起来。
     * 快速失败路径本来就在处理异常，此时再吞掉一个异常会让真正的根因彻底丢失。
     *
     * @param remainingKeys 尚未执行的节点 key 列表
     * @param ctx           执行上下文（本方法不读它，保留参数是为了将来写执行记录时能用上）
     * @param listener
     */
    private void cancelRemaining(List<String> remainingKeys, ExecutionContext ctx,ExecutionListener listener) {
        for (String nodeKey : remainingKeys) {
            ExecutionStateMachine.transfer(NodeStatus.PENDING, NodeStatus.CANCELLED);
            // 被取消的节点同样要通知 —— 这是落库最容易漏的一处：
            // 若只在「跑过的节点」上回调，库里这些节点就永远停在 PENDING，
            // 前端看到的是「还在排队」，而这次执行其实早就结束了（违反 FR-EXE-10）。
            // errorMessage 写一句人能看懂的原因，方便事后查「为什么这个节点没跑」。
            notifyNodeFinish(listener, nodeKey, NodeStatus.CANCELLED, null, "上游节点失败，本节点未执行");
        }
    }

    // ==================================================================================
    // 监听器通知：统一在这里「吞掉监听器异常」
    // ==================================================================================

    /**
     * 通知监听器「节点开始」，并吞掉监听器抛出的任何异常。
     *
     * <p><b>为什么必须吞</b>（这是个很容易踩的坑）：
     * 若让监听器的异常自由传播，它会被 {@code runNode} 的兜底 {@code catch (Exception)}
     * 捕获，于是「落库时数据库连不上」被当成「节点执行失败」——
     * 一个本来跑成功的节点在库里变成 {@code FAILED}，问题定位彻底跑偏。
     *
     * <p>语义上监听器是<b>观察者</b>：它只记录事实，不参与决策，所以它的失败
     * 不应改变调度结果。正确做法是记日志、继续跑。
     *
     * <p>吞掉不等于忽略 —— 这里打 WARN 并带上堆栈，出问题能查到。
     */
    private void notifyNodeStart(ExecutionListener listener, String nodeKey) {
        try {
            listener.onNodeStart(nodeKey);
        } catch (Exception e) {
            log.warn("执行监听器 onNodeStart 抛异常，已忽略：nodeKey={}", nodeKey, e);
        }
    }

    /**
     * 通知监听器「节点到达终态」，并吞掉监听器抛出的任何异常。理由同 {@link #notifyNodeStart}。
     *
     * @param nodeKey      节点业务键
     * @param status       终态（SUCCESS / FAILED / CANCELLED）
     * @param output       成功时的输出，否则 null
     * @param errorMessage 失败/取消原因，否则 null
     */
    private void notifyNodeFinish(ExecutionListener listener, String nodeKey, NodeStatus status,
                                  String output, String errorMessage) {
        try {
            listener.onNodeFinish(nodeKey, status, output, errorMessage);
        } catch (Exception e) {
            log.warn("执行监听器 onNodeFinish 抛异常，已忽略：nodeKey={}, status={}", nodeKey, status, e);
        }
    }
}
