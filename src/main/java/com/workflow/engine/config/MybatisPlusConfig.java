package com.workflow.engine.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 插件配置。
 *
 * <p><b>为什么需要这个类</b>：MyBatis-Plus 的分页<b>不是开箱即用</b>的。
 * 直接调 {@code mapper.selectPage(...)} 而没注册分页拦截器的话，它不会报错，
 * 而是把 {@code LIMIT} 悄悄丢掉 —— 你以为在查第 1 页 10 条，实际是全表返回，
 * 数据量一大就把内存打爆。这是 MP 最常见的一个"静默失败"。
 *
 * <p><b>拦截器链的机制</b>：{@link MybatisPlusInterceptor} 是一个插件容器，
 * 内部维护一条责任链，SQL 执行前会依次穿过每个 InnerInterceptor 做改写。
 * 分页拦截器干的事就是：拦住原始 SQL → 改写成带 {@code LIMIT ?, ?} 的 SQL 执行 →
 * 再单独发一条 {@code COUNT(*)} 查出总数 → 组装成 {@code IPage} 对象返回。
 * 所以一次分页查询在 MySQL 上实际是<b>两条 SQL</b>。
 *
 * <p><b>为什么要指定 {@link DbType#MYSQL}</b>：不同数据库的分页语法不一样
 * （MySQL 用 {@code LIMIT}、Oracle 用 {@code ROWNUM}、SQL Server 用 {@code OFFSET ... FETCH}），
 * 拦截器得知道目标方言才能生成正确 SQL。显式写死比让它自动探测更稳，也省掉一次探测开销。
 *
 * <p><b>依赖提醒</b>：{@code PaginationInnerInterceptor} 不在 starter 的传递依赖里 ——
 * 它属于 {@code mybatis-plus-jsqlparser} 模块，而聚合 POM 对该模块标了
 * {@code <optional>true</optional>}，optional 依赖不会往下传递。所以 {@code pom.xml}
 * 里必须单独声明这个模块，否则编译期报 cannot resolve symbol、运行期报 NoClassDefFoundError。
 */
@Configuration
public class MybatisPlusConfig {

    /**
     * 注册 MyBatis-Plus 拦截器容器。
     *
     * <p>方法名 {@code mybatisPlusInterceptor} 会成为 Bean 名。MP 的自动配置按类型装配这个
     * Bean，名字其实随意，但业界约定俗成用这个名字。
     *
     * @return 装好分页拦截器的插件容器
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        // 1. 先建容器（本质是一条拦截器责任链）
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // 2. 往链上挂分页拦截器，并指明"目标数据库是 MySQL"
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        // 3. 交回给 Spring；MP 的自动配置会把它挂到 SqlSessionFactory 上
        return interceptor;
    }

}
