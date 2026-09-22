package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;

/**
 * 节点执行器 —— 一种节点类型具体怎么跑的抽象（<b>策略模式</b>的「策略」）。
 *
 * <p><b>它解决什么问题</b>：如果没有这个接口，{@link DagScheduler} 就得认识每一种节点 ——
 * {@code if (type == LLM) new LlmExecutor().run(...) else if (type == HTTP) ...}。
 * 每加一种节点类型都要改调度器代码，而且调度器（核心）反过来依赖了具体实现。
 * 有了这层抽象，调度器只认 {@code NodeExecutor}，新增节点类型只需注册一个实现类。
 *
 * <p><b>为什么这个接口放在 {@code engine} 包而不是 {@code executor} 包</b>：
 * 依赖方向必须是 {@code executor → engine}（实现依赖抽象）。
 * 如果接口放在 {@code executor}，就变成 {@code engine → executor}（核心依赖实现，方向倒置），
 * 而且会形成 {@code engine ↔ executor} 双向依赖 —— 以后想把 engine 单独复用或测试都做不到。
 * 这叫「<b>端口在核心，适配器在外</b>」（六边形架构）。
 *
 * <p><b>接口设计要点</b>：
 * <ul>
 *   <li>{@link #type()} 返回自己负责的类型 —— 调度器靠它建注册表，
 *       这样注册动作可以由 Spring 自动完成，不必手写一堆 {@code registry.put(...)}</li>
 *   <li>{@link #execute(String)} 入参是<b>已经渲染好</b>的字符串，不是原始模板 ——
 *       「模板插值」是引擎的职责（用 {@link ExecutionContext#render(String)}），
 *       执行器只负责「给我 prompt，我给你结果」。职责单一，执行器也不用认识 ExecutionContext</li>
 *   <li>返回值统一为 {@link NodeResult} —— 成功/失败都是结果，
 *       执行器<b>不抛业务异常</b>（抛不抛由调度器决定怎么处理），这样重试、降级都好接</li>
 * </ul>
 *
 * <p><b>M1 的实现类</b>（TODO 19）：{@code executor.StartExecutor}、{@code EndExecutor}、
 * {@code LlmExecutor}。{@code HttpExecutor} / {@code ConditionExecutor} 属于 M2。
 */
public interface NodeExecutor {

    /**
     * 本执行器负责的节点类型。
     *
     * <p>调度器用它建「类型 → 执行器」的注册表。约定：
     * <b>一个类型只能有一个执行器</b>（重复注册属于配置错误，应在启动时就报错）。
     *
     * @return 节点类型，不能为 null
     */
    NodeType type();

    /**
     * 执行节点。
     *
     * @param input 已经渲染完成的输入字符串（模板中的 {@code {{nodeKey}}} 已被替换为实际值）
     * @return 执行结果；失败时返回 {@link NodeResult#failure(String, long)}，而不是抛异常
     */
    NodeResult execute(String input);
}
