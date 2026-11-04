package com.workflow.engine;

import com.workflow.engine.infra.OpenAiCompatibleProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * workflow-engine 应用启动类（整个工程的唯一入口）。
 *
 * <p><b>职责</b>：只做一件事 —— 引导 Spring Boot 启动。所有业务能力都靠
 * {@code @SpringBootApplication} 触发的自动配置 + 组件扫描装配出来，本类<b>不含任何业务逻辑</b>。
 *
 * <p><b>{@code @SpringBootApplication} 其实是三合一注解</b>，拆开看它干了三件事：
 * <ol>
 *   <li>{@code @SpringBootConfiguration} —— 声明本类是配置类（本质就是 {@code @Configuration}）</li>
 *   <li>{@code @EnableAutoConfiguration} —— <b>自动配置</b>：按 classpath 上已有的 jar 猜你要什么并装配好。
 *       引了 {@code spring-boot-starter-webmvc} 就起内嵌 Tomcat，
 *       引了 {@code mybatis-plus-spring-boot4-starter} 就建好 {@code SqlSessionFactory} 与数据源。
 *       这就是"约定优于配置"的核心，也是为什么本项目没写过一行"创建连接池"的代码却能连上 MySQL。</li>
 *   <li>{@code @ComponentScan} —— 从<b>本类所在包</b>（{@code com.workflow.engine}）开始向下递归扫描
 *       {@code @Component} / {@code @Configuration} / {@code @Mapper} 等注解并注册成 Bean。
 *       ⚠️ 正因如此，<b>启动类必须放在最外层包</b>：一旦被挪进子包（比如 {@code config}），
 *       它的兄弟包就扫不到了，典型症状是"Service 注入不进来"或"Controller 全部 404"，
 *       而且报错信息完全不会提到包路径 —— 属于最难查的一类问题。</li>
 * </ol>
 *
 * <p>与 docs/05-开发规范.md §1.1 的分层约定一致：本类是"入口"，不属于任何业务层，
 * 因此不该出现数据访问、业务判断等代码。
 */
@EnableScheduling
@SpringBootApplication
// 显式注册配置属性类：本项目此前没有任何 @ConfigurationProperties 绑定类，
// 不会靠 @ConfigurationPropertiesScan 自动发现，所以在这里显式登记（最稳妥）。
// 注意 @EnableConfigurationProperties 与 @ConfigurationPropertiesScan 二选一即可，
// 这里用「点名登记」的写法，新增绑定类时在下面补一项，行为最可预期。
@EnableConfigurationProperties(OpenAiCompatibleProperties.class)
public class WorkflowEngineApplication {

    /**
     * JVM 入口，把启动工作整体交给 {@link SpringApplication}。
     *
     * <p><b>启动流程（按顺序）</b>：准备 Environment（读 yml、命令行参数、环境变量）
     * → 创建 ApplicationContext → 执行 {@code @ComponentScan} 与自动配置、注册 Bean
     * → 刷新容器（实例化单例 Bean）→ 启动内嵌 Tomcat 并监听 9190 端口。
     *
     * <p>配置优先级从低到高：{@code application.yml} &lt; 操作系统环境变量 &lt; 命令行参数。
     * 所以 {@code args} 里的值能临时覆盖 yml，调试时很好用
     * （例如临时换个端口跑：{@code --server.port=8081}，不影响已提交的配置文件）。
     *
     * @param args 命令行参数；Spring Boot 会把 {@code --key=value} 形式的参数解析成配置项
     */
    public static void main(String[] args) {
        SpringApplication.run(WorkflowEngineApplication.class, args);
    }

    /**
     * 把 {@code llm.stub-enabled} 的值顺带喂给 {@link OpenAiCompatibleProperties#setStubEnabled}。
     *
     * <p><b>为什么需要这个桥</b>：{@code @ConfigurationProperties(prefix="llm.openai")} 只绑定
     * {@code llm.openai.*} 子树，看不到 {@code llm.stub-enabled}。而前端「设置」页初始化时，
     * 需要知道「当前到底用的是 stub 还是真模型」。用一个 {@code @Value} 在启动阶段把它读出来、
     * 塞进属性对象，供 {@code LlmSettingsHolder} 取初始值 —— 不改动任何调用链。
     *
     * @param stubEnabled yml 里的 {@code llm.stub-enabled}（缺省 true）
     * @param props       已绑定的 OpenAI 兼容配置对象
     */
    @org.springframework.beans.factory.annotation.Autowired
    public void bridgeStubSwitch(@Value("${llm.stub-enabled:true}") boolean stubEnabled,
                                 OpenAiCompatibleProperties props) {
        props.setStubEnabled(stubEnabled);
    }

}
