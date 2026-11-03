package com.workflow.engine.config;


import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 业务线程池配置。
 *
 * <p>只放一个池：{@code schedulerPool} —— 用于把「一次工作流执行」整体异步化。
 * 节点级并行用 {@code EngineConfig#nodePool()}，两个池职责不同，别混。
 *
 * <p><b>为什么 core=4</b>：同一时刻最多 4 个执行任务真正在跑，超出的排队。
 * 对应 LLD §5 线程模型。
 *
 * <p><b>为什么 daemon + destroyMethod="shutdown"</b>：daemon 保证单元测试跑完 JVM 能退出；
 * shutdown 让 Spring 容器关闭时优雅停池。二者双保险。
 */
@Configuration
public class ThreadPoolConfig {

    @Bean(destroyMethod = "shutdown")
    public ExecutorService schedulerPool() {
        AtomicInteger seq = new AtomicInteger(1);
        return Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "workflow-scheduler-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }
}
