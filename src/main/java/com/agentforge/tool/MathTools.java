package com.agentforge.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 计算类工具。
 * <p>
 * ⚠️ 为什么模型需要"算数工具"：大模型算大数乘法经常出错，
 * 而且它出错时"看起来很自信"。给了工具之后，算术由 JVM 执行，结果必然准确。
 */
@Slf4j
@Component
public class MathTools implements AgentTool {

    @Tool(name = "calculate",
            description = "对两个数字做一次四则运算。当用户要求计算、求值、算数时调用。只支持 + - * / 四种运算。")
    public String calculate(
            @ToolParam(description = "左操作数，例如 1837") double a,
            @ToolParam(description = "运算符，只能是 + - * / 之一") String op,
            @ToolParam(description = "右操作数，例如 49") double b) {

        log.info("工具调用：calculate({}, {}, {})", a, op, b);

        // ⚠️ 参数不合法时【返回错误文本】而不是抛异常：
        //    模型看到"除数不能为 0"会向用户解释；抛异常虽然也能被兜住，
        //    但错误信息会带上堆栈味道，模型不太好组织语言。
        if (op == null || op.isBlank()) {
            return "运算符不能为空，只能是 + - * / 之一";
        }

        double result;
        switch (op.trim()) {
            case "+" -> result = a + b;
            case "-" -> result = a - b;
            case "*" -> result = a * b;
            case "/" -> {
                if (b == 0) {
                    return "除数不能为 0";
                }
                result = a / b;
            }
            default -> {
                return "不支持的运算符：" + op + "，只能是 + - * / 之一";
            }
        }

        // 整数结果去掉小数点，避免回答"90013.0"这种别扭格式
        String formatted = (result == Math.rint(result) && !Double.isInfinite(result))
                ? String.valueOf((long) result)
                : String.valueOf(result);

        return a + " " + op + " " + b + " = " + formatted;
    }
}