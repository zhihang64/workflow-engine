package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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

    /**
     * 并行执行用的线程池（M2-A 引入）。
     *
     * <p>固定 4 个线程，含义是「同一层最多同时并行跑 4 个节点」。定太小并行没意义，
     * 定太大恐打满下游 LLM/HTTP 连接（08 文档风险 R2 要求「线程池限定容量」）。
     * 用 {@code newFixedThreadPool} 而非 cached：cached 会无限建线程，节点一多即 OOM 或触发限流。
     *
     * <p>生命周期：本类由 Spring 单例持有，线程池贯穿应用生命周期，不必每次 schedule 新建。
     * 线池内是 daemon 线程，应用退出不阻塞 JVM 关闭。
     */
    private final ExecutorService nodePool;

    /**
     * 构造器：从一组执行器建出注册表。
     *
     * @param executors 所有可用的执行器；Spring 注入 {@code List<NodeExecutor>} 时会自动收集全部实现类
     * @throws IllegalArgumentException 列表为空、含 null 元素、元素 type() 为 null、或同一类型重复注册
     */
    public DagScheduler(List<NodeExecutor> executors) {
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

        // ===== 第 3 步：建并行线程池（放在 registry 赋值之后，前面抛异常就不建无用资源） =====
        // daemon 线程：主线程退出即随之退出，不会拖着 JVM 不让关。
        this.nodePool = Executors.newFixedThreadPool(
                4,
                r -> {
                    Thread t = new Thread(r, "dag-node-worker");
                    t.setDaemon(true);
                    return t;
                });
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

        // 把分层结果展平成一份，供「算剩余未执行节点」用。
        List<String> all = levels.stream().flatMap(List::stream).toList();

        // ===== 第 6 步：逐层推进（层内并行）+ 快速失败 =====
        // 与 M1 的区别：同一层的节点并发执行，本层全部完成后才进入下一层。
        // 同层节点互不依赖（拓扑分层的定义），所以并行安全；跨层必须串行（否则下游可能早于上游）。

        // 记录「已正常跑完」的节点，供失败时算「还剩哪些没跑」。
        // 为什么不再用 processed 计数器：并行时多个节点同时在跑，「跑完几个」不再是顺序递增的整数，
        // 用集合记录「谁跑完了」才准确。用线程安全 Set：多线程同时 add。
        java.util.Set<String> finished = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

        try {
            for (List<String> level : levels) {
                List<Future<?>> futures = new ArrayList<>(level.size());

                for (String nodeKey : level) {
                    WorkflowNode node = nodeByKey.get(nodeKey);
                    // 先全部 submit（提交即返回，不阻塞）——这样同层的 B、C 才能同时开跑。
                    // 若 submit 一个就 get 一个，就退化成串行了。
                    futures.add(nodePool.submit(() -> {
                        runNode(node, ctx, effective);
                        // runNode 正常返回才走到这里，说明该节点成功。失败会抛异常、跳过此行。
                        finished.add(nodeKey);
                    }));
                }

                // 再统一 get 等待本层全部完成；任一失败就中断整条工作流（快速失败）。
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (ExecutionException e) {
                        // 关键坑：任务在别的线程里抛的异常被包成 ExecutionException，
                        // 真正原因在 getCause()。直接 catch NodeExecutionException 是抓不到的。
                        Throwable cause = e.getCause();
                        if (cause instanceof NodeExecutionException nee) {
                            throw nee;
                        }
                        throw new NodeExecutionException(null, "并行执行节点时发生未预期异常", cause);
                    } catch (InterruptedException e) {
                        // 等待期间被中断（如应用关闭）：恢复中断标志，转成节点异常向上传播。
                        Thread.currentThread().interrupt();
                        throw new NodeExecutionException(null, "等待并行节点完成时被中断", e);
                    }
                }
            }
            return NodeStatus.SUCCESS;

        } catch (NodeExecutionException e) {
            // 快速失败：把「还没跑完」的节点统一标 CANCELLED。
            // 并行下不能按 processed 下标切 —— 失败那一层里，兄弟节点可能已完成/在执行/未调度。
            // 用「全集 all - 已完成 finished - 失败节点本身」求差集（失败节点已是 FAILED，不可再标 CANCELLED）。
            String failedKey = e.getNodeKey();
            List<String> remaining = all.stream()
                    .filter(k -> !finished.contains(k))
                    .filter(k -> !k.equals(failedKey))
                    .toList();
            cancelRemaining(remaining, ctx, effective);
            return NodeStatus.FAILED;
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
