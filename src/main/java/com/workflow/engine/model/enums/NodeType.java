package com.workflow.engine.model.enums;

/**
 * 节点类型 —— 决定一个节点由哪个执行器来处理。
 *
 * <p>对应数据库列 {@code workflow_nodes.node_type}（VARCHAR）。
 * MyBatis-Plus 会把枚举按 {@code name()} 写入/读取，数据库里存的是 {@code START}、
 * {@code LLM} 这样的字符串。
 *
 * <p><b>为什么用枚举而不是裸字符串</b>（原实体注释里预留的问题，这里给出答案）：
 * <ul>
 *   <li><b>编译期纠错</b>：写成 {@code "LLLM"} 字符串要等运行时查不到执行器才发现；
 *       枚举写错 IDE 当场标红，编译直接不过</li>
 *   <li><b>可穷举</b>：{@code switch} 能穷举全部分支，新增类型时编译器会提示所有漏改的地方</li>
 *   <li><b>可作 Map 的 key 且高效</b>：执行器注册表用 {@code EnumMap<NodeType, NodeExecutor>}，
 *       底层是数组，比字符串 hash 更快也更省内存</li>
 *   <li><b>可携带元数据</b>：需要「这个类型是否需要 config」这类规则时，
 *       作为枚举方法加在这里，而不是散落到业务代码里做 if 判断</li>
 * </ul>
 *
 * <p><b>与 LLD 的对应关系</b>：LLD §2.4 按类型定义了 config JSON schema ——
 * LLM 用 {@code model/promptTemplate/temperature}，HTTP 用 {@code method/url/...}，
 * CONDITION 用 {@code expression}；START / END 没有 config。
 * 这种「按类型分派不同字段」的做法正是策略模式的动机。
 *
 * <p><b>M1 范围说明</b>：M1 只需跑通直线图 {@code START → LLM → END}，
 * 因此这三个类型是 M1 必须实现的。{@code HTTP} 与 {@code CONDITION} 属于 M2
 * （条件路由 FR-EXE-05）。枚举先列出来，是为了让数据库中可能存在的同类数据能被正确解析 ——
 * 事后追加枚举值虽不破坏代码，但提前留位让 LLD 与代码一次对齐，读者不会误以为漏了。
 */
public enum NodeType {

    /** 起始节点：工作流的入口，把全局输入交给下游。无 config。 */
    START,

    /** 结束节点：工作流的出口，汇总结果。无 config。 */
    END,

    /**
     * 大模型节点：按 promptTemplate 渲染出 prompt，调用 LLM 并返回文本。
     *
     * <p>config 见 LLD §2.4：{@code model} / {@code promptTemplate} / {@code temperature}。
     */
    LLM,

    /**
     * HTTP 请求节点（M2 实现）：按 method/url/headers/bodyTemplate 发起请求。
     *
     * <p>config 见 LLD §2.4。
     */
    HTTP,

    /**
     * 条件分支节点（M2 实现）：对 expression 求值，
     * 只让选中端口（{@code source_port ∈ {true, false}}）的出边继续走，
     * 另一侧分支及其后裔统一标 SKIPPED（LLD §3.1）。
     */
    CONDITION,

    /**
     * Agent 节点（V1.1-D5-6）：在 DAG 内部跑一个 ReAct 循环，可自主调用工具（工具白名单见 config）。
     *
     * <p>config 建议字段：{@code goal}（任务目标）/ {@code model} / {@code temperature} /
     * {@code allowedTools}（工具名数组，空表示不限制）。
     *
     * <p><b>这是本引擎的差异化卖点</b>：Dify/n8n 把 Agent 和 Workflow 割裂，而本引擎里
     * Agent 只是 DAG 的一个普通节点 —— 它与落库/SSE/乐观锁/条件路由/回放这些既有能力天然兼容，
     * 因为 {@code AgentExecutor} 走的就是 {@code NodeExecutor} 这条统一接缝。
     */
    AGENT;

    /**
     * 本类型是否需要在 {@code workflow_nodes.config} 里提供配置。
     *
     * <p>用途：发布/校验工作流时提前发现「LLM 节点没配 promptTemplate」，
     * 而不是等执行到那一步才炸。
     * 把「要不要 config」这条规则挂在枚举上，业务代码就不必到处写
     * {@code if (type == START || type == END) ...} 这种散落判断。
     *
     * @return 需要 config 返回 true
     */
    public boolean requiresConfig() {
        return this != START && this != END;
    }
}
