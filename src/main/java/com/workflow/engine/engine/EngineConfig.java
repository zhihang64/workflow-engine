package com.workflow.engine.engine;


import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 引擎核心 Bean 装配。
 *
 * <p>M2-A 起 {@link DagScheduler} 需要一个线程池来并行执行「同层节点」，
 * 所以这里同时提供 {@link #nodePool()} 这个 Bean —— 生命周期交给 Spring 管理
 * （容器关闭时会自动调用 {@code shutdown()}，不必手动处理）。
 */
@Configuration
public class EngineConfig {

    /**
     * 节点执行用的固定大小线程池。
     *
     * <p>容量取 4：够同一层几个节点并行，又不至于开太多线程加剧上下文切换与
     * 「并行 bug 难复现」的问题（对应计划 §3 风险 R2「线程池限定容量」）。
     * 用守护线程（daemon），避免它阻止 JVM 退出。
     */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService nodePool() {
        return Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "dag-node-worker");
            t.setDaemon(true);
            return t;
        });
    }

    @Bean
    public DagScheduler dagScheduler(List<NodeExecutor> executors, ExecutorService nodePool) {
        return new DagScheduler(executors, nodePool);
    }
}
