package com.workflow.engine.agent.tool.builtin;

import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 内置工具：四则运算计算器。
 *
 * <p><b>为什么是第一个工具</b>：验收标准就是「Agent 自主算 3×7+1」。
 * 计算器结果确定、易断言，最适合作为 ReAct「Thought→Action→Observation→FinalAnswer」
 * 完整闭环的最小验证工具。
 *
 * <p><b>为什么自己写表达式解析而不用 {@code ScriptEngine}</b>：
 * JDK 21 已移除 Nashorn，且用脚本引擎执行模型给的表达式有注入风险。
 * 这里实现一个<b>只认数字和 + - * / ( ) 的递归下降解析器</b> —— 面小而安全，
 * 遇到任何非法字符直接拒绝。这比引入一个表达式库更可控，也更能讲清原理。
 *
 * <p><b>参数 schema</b>：{@code {"expression": string}}，与模型约定的 {@code args} 对齐。
 */
@Component
public class CalculatorTool implements Tool {

    /** Jackson 3 解析器（线程安全，长期复用）。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入。
     *
     * @param objectMapper JSON 解析器
     */
    public CalculatorTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "对数学表达式求值，支持 + - * / 和括号，例如 \"3*7+1\"";
    }

    @Override
    public String parametersSchema() {
        return "{\"type\":\"object\",\"properties\":{\"expression\":{\"type\":\"string\"}},\"required\":[\"expression\"]}";
    }

    @Override
    public ToolResult execute(String argumentsJson) {
        String expression;
        try {
            JsonNode root = objectMapper.readTree(argumentsJson == null ? "{}" : argumentsJson);
            expression = root.path("expression").asString(null);
        } catch (Exception e) {
            return ToolResult.failure("calculator 参数不是合法 JSON：" + e.getMessage());
        }
        if (expression == null || expression.isBlank()) {
            return ToolResult.failure("calculator 缺少参数 expression");
        }
        try {
            double value = new Parser(expression).parse();
            // 用 BigDecimal 去掉浮点尾差（如 21.000000000000004），最多保留 10 位小数再 stripTrailingZeros。
            // 3*7+1 这类整数结果会干干净净输出 "22"。
            BigDecimal clean = BigDecimal.valueOf(value).setScale(10, RoundingMode.HALF_UP).stripTrailingZeros();
            return ToolResult.success(clean.toPlainString());
        } catch (ArithmeticException e) {
            return ToolResult.failure("计算错误：" + e.getMessage());
        } catch (IllegalArgumentException e) {
            return ToolResult.failure("表达式非法：" + e.getMessage());
        }
    }

    /**
     * 递归下降表达式解析器。
     *
     * <p>文法：
     * <pre>
     * expr   := term (('+'|'-') term)*
     * term   := factor (('*'|'/') factor)*
     * factor := '-' factor | number | '(' expr ')'
     * </pre>
     * 每层只处理自己那一级运算符、把下一级委托下去，天然实现了乘除优先于加减、括号最优先。
     */
    private static final class Parser {
        private final String src;
        private int pos;

        Parser(String src) {
            this.src = src;
            this.pos = 0;
        }

        /** 解析整式并要求消费完全部输入（防止 "1+2 垃圾" 被当作合法）。 */
        double parse() {
            double value = parseExpression();
            skipSpaces();
            if (pos < src.length()) {
                throw new IllegalArgumentException("无法解析的字符：" + src.charAt(pos));
            }
            return value;
        }

        private double parseExpression() {
            double value = parseTerm();
            while (true) {
                skipSpaces();
                if (eat('+')) {
                    value += parseTerm();
                } else if (eat('-')) {
                    value -= parseTerm();
                } else {
                    return value;
                }
            }
        }

        private double parseTerm() {
            double value = parseFactor();
            while (true) {
                skipSpaces();
                if (eat('*')) {
                    value *= parseFactor();
                } else if (eat('/')) {
                    double divisor = parseFactor();
                    if (divisor == 0) {
                        throw new ArithmeticException("除以零");
                    }
                    value /= divisor;
                } else {
                    return value;
                }
            }
        }

        private double parseFactor() {
            skipSpaces();
            if (eat('-')) {
                return -parseFactor();
            }
            if (eat('(')) {
                double value = parseExpression();
                skipSpaces();
                if (!eat(')')) {
                    throw new IllegalArgumentException("缺少右括号");
                }
                return value;
            }
            return parseNumber();
        }

        private double parseNumber() {
            skipSpaces();
            int begin = pos;
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) {
                pos++;
            }
            if (begin == pos) {
                throw new IllegalArgumentException("此处应为数字");
            }
            try {
                return Double.parseDouble(src.substring(begin, pos));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("数字格式错误：" + src.substring(begin, pos));
            }
        }

        private boolean eat(char c) {
            if (pos < src.length() && src.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private void skipSpaces() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }
    }
}
