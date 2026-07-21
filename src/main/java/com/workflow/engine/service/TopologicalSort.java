package com.workflow.engine.service;

import java.util.*;

/**
 * 拓扑排序工具 — Kahn 算法实现
 * 
 * 目标：给定节点列表 + 连线列表，返回一个"可以按顺序执行"的节点排列。
 * 
 * 输入示例：
 *   nodes = ["start", "http", "llm", "end"]
 *   edges = [("start","http"), ("http","llm"), ("llm","end")]
 * 
 * 输出：
 *   ["start", "http", "llm", "end"]
 */
public class TopologicalSort {

    /**
     * Kahn 算法：每次找入度为 0 的节点，执行后移除它的出边
     * 
     * 你需要完成这个方法。
     * 
     * 伪代码提示：
     * 1. 建立邻接表：Map<节点, List<它指向的节点>>
     * 2. 建立入度表：Map<节点, 入度数量>
     * 3. 入度为 0 的节点入队列
     * 4. 循环：出队 → 加入结果 → 其子节点入度 -1 → 入度为 0 就入队
     * 5. 返回结果
     *
     * @param edges 连线列表，每条是 [source, target]
     * @return 拓扑排序后的 nodeKey 列表
     */
    public static List<String> sort(List<String[]> edges) {
        // ===== 你的代码写在这里 =====
        
        // TODO: 1. 建立邻接表和入度表
        Map<String,List<String>> adj=new HashMap<>();
        Map<String,Integer> inDegree=new HashMap<>();
        for(String[] edge:edges){
            String source=edge[0];
            String target=edge[1];
            adj.computeIfAbsent(source, k -> new ArrayList<>()).add(target);
            inDegree.putIfAbsent(source, 0);
            inDegree.put(target, inDegree.getOrDefault(target, 0) + 1);
        }
        
        // TODO: 2. 入度为 0 的入队列
        Queue<String> queue = new LinkedList<>();
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.offer(entry.getKey());
            }
        }
        
        // TODO: 3. 循环处理
        while (!queue.isEmpty()) {
            String node = queue.poll();
            result.add(node);
            List<String> neighbors = adj.getOrDefault(node, new ArrayList<>());
            for (String neighbor : neighbors) {
                inDegree.put(neighbor, inDegree.get(neighbor) - 1);
                if (inDegree.get(neighbor) == 0) {
                    queue.offer(neighbor);
                }
            }
        }
        // TODO: 4. 返回结果
        
        return result;
    }

    // ---------- 测试方法（不用改） ----------
    public static void main(String[] args) {
        // 测试1：简单直线
        List<String[]> edges1 = List.of(
            new String[]{"start", "http"},
            new String[]{"http", "llm"},
            new String[]{"llm", "end"}
        );
        System.out.println("直线: " + sort(edges1));
        // 期望: [start, http, llm, end]

        // 测试2：分叉
        List<String[]> edges2 = List.of(
            new String[]{"start", "a"},
            new String[]{"start", "b"},
            new String[]{"a", "c"},
            new String[]{"b", "c"}
        );
        System.out.println("分叉: " + sort(edges2));
        // 期望: [start, a, b, c] 或 [start, b, a, c]（a 和 b 顺序无所谓）
    }
}
