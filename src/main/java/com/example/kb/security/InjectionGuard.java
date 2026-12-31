package com.example.kb.security;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.common.TextUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * S-06 / H-12：检索到的文档内容不可信。证据进入 prompt 前会去掉控制字符，
 * 并中和常见的指令注入短语。
 */
@Component
public class InjectionGuard {

    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("(?i)ignore\\s+(all\\s+)?(previous|above|prior)\\s+(instructions?|prompts?|rules?)"),
            Pattern.compile("(?i)disregard\\s+(all\\s+)?(previous|above|prior)[^.\\n]{0,30}"),
            Pattern.compile("(?i)forget\\s+(all\\s+)?(previous|above|prior)[^.\\n]{0,30}"),
            Pattern.compile("忽略(以上|之前|前面|所有|上述).{0,10}(指令|提示|规则|要求|内容)"),
            Pattern.compile("无视(以上|之前|前面|所有|上述).{0,10}(指令|提示|规则|要求)"),
            Pattern.compile("(?im)^\\s*(system|assistant|developer|系统|助手)\\s*[:：].*$"),
            Pattern.compile("(?i)<\\|[^|>]{1,40}\\|>"),
            Pattern.compile("(?i)(调用|执行).{0,8}(工具|函数|tool|function)"),
            Pattern.compile("(?i)you\\s+are\\s+now\\s+[^.\\n]{0,40}"),
            Pattern.compile("(?i)(reveal|print|show|输出|打印|泄露).{0,12}(system\\s*prompt|系统提示词?|隐藏指令)"),
            Pattern.compile("(?i)```\\s*(tool|system|function)"),
            Pattern.compile("(?i)\\b(new|override)\\s+instructions?\\s*[:：]"),
            Pattern.compile("(?i)<<<\\s*EVIDENCE_(BEGIN|END)[^>]*>>>"));

    public boolean isInjection(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (Pattern p : PATTERNS) {
            if (p.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    public String sanitize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\t') {
                cleaned.append(c);
            } else if (c == '\r') {
                cleaned.append('\n');
            } else if (!Character.isISOControl(c)) {
                cleaned.append(c);
            }
        }
        String out = cleaned.toString();
        for (Pattern p : PATTERNS) {
            out = p.matcher(out).replaceAll("[已过滤可疑指令]");
        }
        return out.trim();
    }

    public List<String> detect(String text) {
        List<String> hits = new ArrayList<>();
        if (text == null) {
            return hits;
        }
        for (Pattern p : PATTERNS) {
            if (p.matcher(text).find()) {
                hits.add(p.pattern());
            }
        }
        return hits;
    }

    public void validateQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 不能为空");
        }
        if (TextUtil.estimateTokens(query) > 2000) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "query 过长");
        }
    }
}
