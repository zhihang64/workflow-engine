package com.workflow.engine;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 应用上下文冒烟测试（Spring Initializr 生成的默认测试）。
 *
 * <p><b>它到底测了什么</b>：{@code contextLoads} 的方法体是空的，但
 * {@code @SpringBootTest} 会在方法执行<b>之前</b>把整个 Spring 容器真实启动一遍。
 * 只要数据源配置、MyBatis-Plus 装配、Bean 之间的依赖有一处不对，容器就刷新失败、
 * 这个测试就会红。所以它验证的是"<b>应用能不能装起来</b>"，而不是业务逻辑。
 * 放在 M1 的意义：它是 {@code mvn -B verify} 能拦住"配置写错了却照样打包"的第一道闸。
 *
 * <p><b>前置条件</b>：本机 MySQL 必须已启动、且 {@code workflow_engine} 库已按
 * {@code src/main/resources/schema.sql} 建好 —— 否则数据源初始化失败，测试会红。
 * （这也是 docs/05-开发规范.md §4 里 CI 流水线尚未启用的原因之一：
 * 云端 Runner 上还没有可连的数据库，等接 Testcontainers 或 H2 再开。）
 *
 * <p><b>为什么现在够用</b>：本测试用默认的 MOCK 环境 —— 不真起 Tomcat、不占 9190 端口，
 * 所以支持并行跑、也不会和本地已启动的应用抢端口。将来写接口层测试时，
 * 再改用 {@code @AutoConfigureMockMvc}（测 Controller）或随机端口
 * （{@code @SpringBootTest(webEnvironment = RANDOM_PORT)}）来做真实的 HTTP 调用。
 */
@SpringBootTest
class WorkflowEngineApplicationTests {

    /**
     * 容器能否成功装载。
     *
     * <p>断言在"容器启动失败即抛异常"这件事上天然成立，方法体无需写断言。
     * 命名沿用 Initializr 的既有约定，便于与 Spring 官方文档对照。
     */
    @Test
    void contextLoads() {
    }

}
