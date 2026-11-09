package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一次工作流执行的「公共黑板」：记录全局输入，并收集各节点的产出。
 *
 * <p><b>为什么需要它？</b>节点之间不允许直接互相调用 —— LLM 节点想拿 START 的输入，
 * 它不该认识 START 那个类，否则每加一条边就要改代码。所以约定：所有产出统一扔进这块黑板，
 * 下游节点按 {@code nodeKey} 来取。整张图里所有节点共享同一个 {@code ExecutionContext} 实例。
 *
 * <p><b>线程安全</b>：DAG 分层调度中，同一层的节点是<b>并行</b>执行的，
 * 会有多个线程同时调用 {@link #putOutput} —— 因此 {@code nodeOutputs} 必须用并发容器。
 *
 * @see NodeResult 单个节点的产出
 * @see MissingReferenceException 模板引用了不存在的节点输出时抛出
 */
public class ExecutionContext {

    /**
     * 占位符正则：匹配形如 {@code {{nodeKey}}} 的片段。
     *
     * <p>拆开看：{@code \\{\\{} 匹配两个左花括号（花括号在正则里是量词，必须转义）、
     * {@code ([\\w.]+)} 用括号捕获「若干个字母数字下划线或点」、{@code }} 匹配两个右花括号。
     * 调用 {@code matcher.group(1)} 拿到的就是括号里捕获的那段（如 {@code node_2}）。
     *
     * <p>编译成 {@code static final} 常量复用：{@code Pattern.compile} 开销不小，
     * 放在 render 里每次调用都编译一遍是浪费。
     */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([\\p{L}\\p{N}_.]+)}}");

    /** 本次工作流的全局输入（触发执行时传入的参数），构建后不再改动。 */
    private final Map<String, Object> globalInput;

    /** 本次执行的主键，可为 null；AGENT 等需要推送执行级事件的节点会读取它。 */
    private final Long executionId;

    /**
     * 各节点产出：nodeKey → NodeResult。
     *
     * <p>必须用 {@link ConcurrentHashMap}：同层节点并行执行，会有多个线程同时 put。
     * 普通 {@code HashMap} 在多线程 put 触发扩容的瞬间会丢数据，而且<b>不报任何错</b>，
     * 只表现为「结果偶尔少一个节点」—— 最难查的一类 bug。
     */
    private final Map<String, NodeResult> nodeOutputs = new ConcurrentHashMap<>();

    /**
     * @param globalInput 全局输入，允许为 null（视为空）
     */
    public ExecutionContext(Map<String, Object> globalInput) {
        this(globalInput, null);
    }

    /**
     * @param globalInput 全局输入，允许为 null（视为空）
     * @param executionId 本次执行的主键，可为 null（单测/手工调度场景）；
     *                    供需要感知「自己在哪次执行里」的节点类型（如 AGENT 推 SSE）取用。
     */
    public ExecutionContext(Map<String, Object> globalInput, Long executionId) {
        // 防御性拷贝 + 转不可变：调用方事后改自己那张 map，不会影响本次执行的结果。
        // 这里没用 Map.copyOf()，因为它不允许 null 值（会直接 NPE），而用户输入里出现 null 值很常见。
        // 用 LinkedHashMap 包一层还能保持插入顺序，日志与调试输出更好读。
        this.globalInput = globalInput == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(globalInput));
        this.executionId = executionId;
    }

    /** @return 本次执行的主键；未绑定时返回 null */
    public Long getExecutionId() {
        return executionId;
    }

    /**
     * 记录某个节点的产出（节点执行完由调度器调用）。
     *
     * @param nodeKey 节点在图中的唯一标识
     * @param result  该节点的执行结果
     */
    public void putOutput(String nodeKey, NodeResult result) {
        // 提前拦住 null：否则 key 为 null 时 ConcurrentHashMap 会抛 NPE，
        // 而报错栈指向容器内部，离真正的调用方很远，不如在这里给出明确信息
        if (nodeKey == null || result == null) {
            throw new IllegalArgumentException("nodeKey 与 result 均不能为 null");
        }

        nodeOutputs.put(nodeKey, result);
    }

    /**
     * 按 nodeKey 取某个节点的产出。
     *
     * @return 该节点的结果；节点尚未执行或不存在时返回 {@code null}
     */
    public NodeResult getOutput(String nodeKey) {
        return nodeOutputs.get(nodeKey);
    }

    /**
     * 取全部节点产出的<b>只读视图</b>（用于日志、SSE 推送、结果落库）。
     *
     * <p>注意这是视图而非快照：底层 map 后续新增节点，这里也会跟着变。
     */
    public Map<String, NodeResult> getOutputs() {
        return Collections.unmodifiableMap(nodeOutputs);
    }

    /** @return 本次执行的全局输入（只读） */
    public Map<String, Object> getGlobalInput() {
        return globalInput;
    }

    /**
     * 模板插值：把字符串里的 {@code {{nodeKey}}} 替换成对应节点的实际输出。
     *
     * <p>例：START 节点输出了 {@code "今天天气不错"}，LLM 节点的配置是
     * {@code "请总结：{{start}}"} → render 之后得到 {@code "请总结：今天天气不错"}。
     *
     * @param template 含占位符的原始模板；为 null 或空串时原样返回
     * @return 替换后的字符串
     * @throws MissingReferenceException 引用的节点输出不存在（拼错 key 或上游还没跑）
     */
    public String render(String template) {
        // ===== 第 1 步：空值直接返回，省掉下面编译正则、建对象的一整套开销 =====
        if (template == null || template.isEmpty()) {
            return template;
        }

        // ===== 第 2 步：准备匹配器与结果缓冲 =====
        Matcher matcher = PLACEHOLDER.matcher(template);
        // 用 StringBuilder 而不是 String += ：String 不可变，循环里拼接会反复新建对象。
        // （同理也不用 StringBuffer：它是给多线程共享场景准备的、每个方法都加锁，
        //   而这里的 sb 是方法内局部变量，根本不可能被其它线程碰到，用它是白付同步开销。）
        StringBuilder sb = new StringBuilder();

        // ===== 第 3 步：逐个找到 {{...}} 并替换 =====
        // find() 每调用一次就往后找下一处匹配，返回 false 表示找完了
        while (matcher.find()) {
            String spec = matcher.group(1);   // group(1) = 正则里第一个括号捕获到的内容，即占位符里的 key

            int dot = spec.indexOf('.');
            if (dot >= 0) {
                // v1 只支持 {{nodeKey}}。带点的 JSON 路径取值（LLD §3.2 的 {{n.title}}）留到 M2。
                // ⚠️ 这里必须显式报错，绝不能「忽略 .title 只取整个输出」——
                //    那样拿到的是静默的错误结果，比直接崩溃难查得多。
                // 用 UnsupportedOperationException（语义 = 该功能尚未实现），
                // 而不是 MissingReferenceException（语义 = 引用了一个不存在的东西）；
                // 上层异常处理器要靠类型区分「功能不支持(500)」和「引用不存在(400)」。
                throw new UnsupportedOperationException(
                        "暂不支持 JSON 路径取值：{{" + spec + "}}，请直接引用整个节点输出（计划 M2 支持）");
            }

            // 从「黑板」上取这个节点的产出
            NodeResult result = nodeOutputs.get(spec);
            String value;
            if (result != null) {
                value = result.output() == null ? "" : result.output();
            } else if (globalInput.containsKey(spec)) {
                Object raw = globalInput.get(spec);
                value = raw == null ? "" : String.valueOf(raw);

            }else {
            // 带上「当前已有哪些 key」：排查时一眼看出是 key 拼错了、还是上游节点压根没跑
                throw new MissingReferenceException(
                        "模板引用了不存在的节点输出：{{" + spec + "}}，当前已有节点输出：" + nodeOutputs.keySet()+",全局输入:"+globalInput.keySet(),
                        spec);
            }

            // 节点跑成功但没有输出内容 → 替换成空串，不算错误
//            String value = result.output() == null ? "" : result.output();

            // ⚠️⚠️ 必须用 Matcher.quoteReplacement 转义！
            // appendReplacement 的第二个参数不是「普通字符串」，里面的 $ 和 \ 有特殊含义
            //（$1 表示第 1 个捕获组、\ 表示转义）。而 LLM 输出里出现「价格 $100」
            // 完全正常，不转义就会抛 IllegalArgumentException: character to be escaped is missing，
            // 或者替换出莫名其妙的内容 —— 这类 bug 只在特定输入下复现，极难排查。
            matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
        }

        // ===== 第 4 步：补上最后一个匹配之后的尾巴 =====
        // appendReplacement 只把「匹配处之前」的内容追加进去，末尾剩余部分必须自己补，
        // 漏了这句 → 最后一个占位符之后的内容会全部丢失（且不一定被测试发现）
        matcher.appendTail(sb);
        return sb.toString();
    }

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    /**
     * 请求取消本次执行。
     *
     * @return 首次取消返回 {@code true}；重复取消返回 {@code false}（幂等）
     */
    public boolean cancel() {
        return cancelled.compareAndSet(false, true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }
}
