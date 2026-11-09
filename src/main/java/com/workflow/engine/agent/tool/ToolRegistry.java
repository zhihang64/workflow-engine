package com.workflow.engine.agent.tool;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 工具注册表 —— 收集所有 {@link Tool} 实现，按名字索引，供 ReAct 循环查询与调用。
 *
 * <p><b>它解决什么问题</b>：ReAct 循环拿到模型说的 {@code action}（工具名）后，
 * 需要 O(1) 找到对应工具。若循环里直接持有 {@code List<Tool>} 每次线性扫名，
 * 工具一多就慢且难看；更重要的是「注册」这件事应该集中在一处，
 * 而不是让 AgentRuntime 关心「系统里到底有哪些工具」。
 *
 * <p><b>为什么用构造器注入 {@code List<Tool>}</b>：Spring 会把这个包里所有
 * {@code @Component} 的 Tool 自动塞进来 —— 新增一个工具只需新建一个实现类，
 * <b>注册表零改动</b>。这正是「开闭原则」：对扩展开放（加工具）、对修改关闭（不改注册表）。
 *
 * <p><b>为什么要做重复名校验</b>：两个工具重名是配置错误，会导致「模型想调 A 却命中 B」这种诡异 bug。
 * <b>启动时就炸</b>远比运行时静默错误好定位 —— 和 DagScheduler 注册执行器时拒绝重复类型是同一个道理。
 */
@Component
public class ToolRegistry {

    /** 工具名 → 工具实例。用 TreeMap 让 {@link #describe()} 输出稳定有序，便于模型提示与测试断言。 */
    private final Map<String, Tool> toolsByName;

    /**
     * 构造器注入 —— Spring 收集容器内全部 Tool 实现。
     *
     * @param tools 容器内所有 {@link Tool} bean（可为空列表）
     * @throws IllegalStateException 存在重复工具名或工具名为空时抛出，启动即失败
     */
    public ToolRegistry(List<Tool> tools) {
        Map<String, Tool> built = new TreeMap<>();
        for (Tool tool : tools) {
            if (tool == null) {
                throw new IllegalStateException("注册的 Tool 列表中含有 null");
            }
            String name = tool.name();
            if (name == null || name.isBlank()) {
                throw new IllegalStateException("工具的 name() 不能为空：" + tool.getClass().getName());
            }
            if (built.containsKey(name)) {
                throw new IllegalStateException("工具名重复注册：" + name);
            }
            built.put(name, tool);
        }
        // ⚠️ 不能用 Map.copyOf：它返回的是「不保证顺序」的不可变 Map，会丢掉 TreeMap 的排序，
        // 导致 names()/describe() 顺序随机、测试与模型提示词都不稳定。用 Collections.unmodifiableMap
        // 包住 TreeMap 才能既不可变又保序。
        this.toolsByName = java.util.Collections.unmodifiableMap(built);
    }

    /**
     * 按名字查工具。
     *
     * @param name 工具名
     * @return 工具（可能为空）—— 用 Optional 迫使调用方显式处理「模型调了个不存在的工具」
     */
    public Optional<Tool> find(String name) {
        return Optional.ofNullable(toolsByName.get(name));
    }

    /**
     * 是否存在指定工具。
     *
     * <p>用于 Agent 的 allowedTools 白名单过滤：模型只能调白名单内的工具。
     *
     * @param name 工具名
     * @return 存在返回 true
     */
    public boolean contains(String name) {
        return toolsByName.containsKey(name);
    }

    /**
     * 全部工具名（有序）。
     *
     * @return 不可变列表
     */
    public List<String> names() {
        return List.copyOf(toolsByName.keySet());
    }

    /**
     * 生成给模型看的工具清单描述 —— 每个工具「名字 + 说明 + 参数 schema」三段式。
     *
     * <p>ReAct 系统提示词里会把这坨贴进去，模型据此决定用哪个工具、参数怎么填。
     * 用 {@code StringBuilder} 拼而非字符串相加，避免循环里产生一堆中间串。
     *
     * @return 多行工具清单文本；无工具时返回提示语
     */
    public String describe() {
        if (toolsByName.isEmpty()) {
            return "（当前没有可用工具）";
        }
        StringBuilder sb = new StringBuilder();
        for (Tool tool : toolsByName.values()) {
            sb.append("- ").append(tool.name()).append("：").append(tool.description())
                    .append("；参数 schema：").append(tool.parametersSchema()).append('\n');
        }
        return sb.toString();
    }
}
