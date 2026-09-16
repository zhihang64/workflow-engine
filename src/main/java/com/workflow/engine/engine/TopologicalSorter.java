package com.workflow.engine.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Kahn 算法的「分层」实现：把一张 DAG 拆成一层一层的节点集合。
 *
 * <p>与教科书里<b>一维</b>的拓扑排序（输出 A→B→C→D 一条链）不同，这里返回
 * {@code List<List<String>>}：内层每个列表就是一层，<b>层内节点互不依赖、可以并行跑；
 * 层间必须先等上一层全部完成</b> —— 这正是调度器「层间串行、层内并行」策略的前提。
 *
 * <p>纯算法、不依赖 Spring 容器与数据库，所以方法写成静态的，并用私有构造禁止实例化。
 */
public final class TopologicalSorter {

    /** 工具类不允许实例化（构造器私有化是 Java 里表达「别 new 我」的惯用手法）。 */
    private TopologicalSorter() {
    }

    /**
     * 分层拓扑排序。
     *
     * @param nodeKeys 全部节点 key（不可为 null，可为空列表）
     * @param edges    有向边，每条是 [sourceKey, targetKey]（不可为 null）
     * @return 分层结果，第 0 层最先执行；每层<b>内部</b>顺序不保证
     * @throws IllegalArgumentException nodeKeys 为 null、边格式非法、或边引用了不存在的节点
     * @throws CyclicGraphException     图中存在环，无法排序
     */
    public static List<List<String>> sort(List<String> nodeKeys, List<String[]> edges) {

        // ================= 第 1 步：参数校验 =================
        // nodeKeys 是后面所有步骤的依据（两张表都靠它建），为 null 就没法开工，直接抛异常
        if (nodeKeys == null) {
            throw new IllegalArgumentException("nodeKeys 不能为 null");
        }
        // 空图：没有节点就没有层。返回空的 levels（注意不是 null，调用方可以直接 for 遍历）
        if (nodeKeys.isEmpty()) {
            return new ArrayList<>();
        }

        // ================= 第 2 步：预置空位（按节点全集把两张表登记一遍）=================
        Map<String, List<String>> adj = new HashMap<>();   // 邻接表：我指向谁（下游）
        Map<String, Integer> inDegree = new HashMap<>();   // 入度表：谁指向我，即我欠几个前置（上游）
        // 这个循环一条边都不看，只负责「摆工位」；少写它会让后面的 get() 返回 null（详见笔记 §5.6）
        for (String key : nodeKeys) {
            adj.put(key, new ArrayList<>());   // 先放个空列表占位，后面才有地方 add
            inDegree.put(key, 0);              // 入度先记 0，等读完边表再修正成真实值
        }

        // ================= 第 3 步：读边表，把真实依赖关系填进去 =================
        for (String[] edge : edges) {
            // 约定每条边是长度为 2 的数组 [source, target]，脏数据先拦住，避免下面取下标越界
            if (edge == null || edge.length < 2) {
                throw new IllegalArgumentException("边必须是 [source, target]");
            }
            String source = edge[0];   // 起点：先执行的那个
            String target = edge[1];   // 终点：被依赖的那个

            // 两个端点必须都在节点全集里（containsKey 判的就是第 2 步预置的那些 key），
            // 否则说明调用方传的「节点」和「边」对不上，属于上游数据错误
            if (!inDegree.containsKey(source) || !inDegree.containsKey(target)) {
                throw new IllegalArgumentException("边引用了不存在的节点：" + source + "->" + target);
            }

            adj.get(source).add(target);                      // 记一条「source 干完会解锁 target」
            inDegree.put(target, inDegree.get(target) + 1);   // target 欠的前置数 +1
        }
        // 到这里 inDegree 才是终值，第 4 步才能用

        // ================= 第 4 步：第 1 层 = 所有入度为 0 的节点 =================
        // 遍历 nodeKeys 而不是遍历 inDegree：顺序稳定，且孤立节点（入度 0 但没边）也在候选里
        List<String> current = new ArrayList<>();
        for (String key : nodeKeys) {
            if (inDegree.get(key) == 0) {   // 没人指向我 = 我不欠任何人 = 现在就能开工
                current.add(key);
            }
        }

        // ================= 第 5 步：剥洋葱，一层一层往下推 =================
        List<List<String>> levels = new ArrayList<>();   // 最终结果，每个元素是一层
        int visited = 0;                                 // 已进过层的节点总数，第 6 步环检测要用
        while (!current.isEmpty()) {                     // current 空 = 没有新的可执行节点，收工

            levels.add(current);        // 当前层就是这一轮的成品，先收进结果
            visited += current.size();  // 记账：这一层处理掉了几个节点

            // next = 下一层的候选。必须是新建的列表 —— 边遍历 current 边往里 add，
            // 会抛 ConcurrentModificationException
            List<String> next = new ArrayList<>();
            for (String key : current) {               // 挨个「完成」当前层的节点
                for (String target : adj.get(key)) {   // 看它解锁了谁
                    int left = inDegree.get(target) - 1;   // 欠的前置少了一个
                    inDegree.put(target, left);            // 必须立刻写回 Map！不写回等于没减
                    if (left == 0) {                       // 债还清了，下一层轮到你
                        next.add(target);
                    }
                }
            }

            current = next;   // 整体替换引用进入下一轮
        }

        // ================= 第 6 步：环检测 =================
        // 正常的图 visited 应正好等于节点总数。少了 → 剩下的节点互相等（成环），
        // 入度永远减不到 0、永远进不了任何一层，而上面的 while 会「安静地」结束、不报任何错
        if (visited < nodeKeys.size()) {
            List<String> cyclic = new ArrayList<>();
            for (String key : nodeKeys) {
                if (inDegree.get(key) > 0) {   // 入度仍 > 0 的，就是环上（或环的下游）的节点
                    cyclic.add(key);
                }
            }
            throw new CyclicGraphException("图中存在环，无法进行拓扑排序", cyclic);
        }

        return levels;
    }
}
