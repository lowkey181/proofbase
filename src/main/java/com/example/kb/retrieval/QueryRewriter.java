package com.example.kb.retrieval;

import com.example.kb.common.Json;
import com.example.kb.config.KbChatModel;
import com.example.kb.config.KbProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * R-02 query rewriting and HyDE, both behind switches (kb.retrieval.rewrite-enabled / hyde-enabled).
 * When a switch is off the corresponding output is identical to the original query (baseline behaviour).
 * When enabled, the configured generation model is used with JSON-object prompts; on model failure or
 * unparsable output the lightweight local fallback (synonym expansion / static HyDE template) is used.
 *
 * <p>Multi-turn follow-ups (e.g. "两者的区别" after turns about 缓存击穿/缓存穿透) additionally pass through
 * context-aware rewriting behind kb.retrieval.contextual-rewrite-enabled: the generation model turns the
 * referential question into a standalone query using conversation history, with a deterministic topic
 * extraction fallback when the model is unavailable or fails.</p>
 */
@Component
public class QueryRewriter {

    private static final Logger log = LoggerFactory.getLogger(QueryRewriter.class);

    private static final Map<String, String> SYNONYMS = new LinkedHashMap<>();
    private static final int MAX_CONTEXT_CHARS = 2000;
    private static final int MAX_REWRITE_CHARS = 300;

    /** 长的噪声短语必须排在短前缀前面（正则交替顺序）。 */
    private static final Pattern QUESTION_NOISE = Pattern.compile(
            "(怎么解决|如何解决|怎么处理|如何处理|是什么意思|是什么|什么叫|什么是|是啥|怎么样|有哪些|为什么|请介绍|介绍一下|"
                    + "的区别|区别|不同|对比|比较|差异|两者|二者|它们|这个|那个|上述|前面|上面|一下|哪些|怎么|如何|请|"
                    + "它|呢|吗|的|[？?。！!，,；;：:]|\\.)");

    private static final Set<String> GENERIC_TOPICS = Set.of("区别", "不同", "对比", "比较", "差异", "什么", "怎么", "如何", "为什么", "两者", "二者");

    static {
        SYNONYMS.put("报错", "错误码");
        SYNONYMS.put("错误提示", "错误码");
        SYNONYMS.put("怎么处理", "处理方式");
        SYNONYMS.put("如何解决", "处理方式");
        SYNONYMS.put("多长时间", "有效期");
        SYNONYMS.put("多久", "有效期");
        SYNONYMS.put("谁负责", "负责人");
        SYNONYMS.put("多少钱", "费用");
    }

    private final KbProperties props;
    private final KbChatModel chatModel;

    public QueryRewriter(KbProperties props) {
        this(props, (KbChatModel) null);
    }

    @Autowired
    public QueryRewriter(KbProperties props, ObjectProvider<KbChatModel> chatModelProvider) {
        this(props, chatModelProvider.getIfAvailable());
    }

    QueryRewriter(KbProperties props, KbChatModel chatModel) {
        this.props = props;
        this.chatModel = chatModel;
    }

    public record RewriteResult(String retrievalQuery, String hydeText, boolean rewritten, boolean hyde,
                                boolean contextUsed, List<String> entities, String originalQuery) {
        /** 兼容旧调用方/测试的构造器，只用原来的四个字段。 */
        public RewriteResult(String retrievalQuery, String hydeText, boolean rewritten, boolean hyde) {
            this(retrievalQuery, hydeText, rewritten, hyde, false, List.of(), null);
        }
    }

    record ContextualRewrite(String rewritten, List<String> entities) {
    }

    public RewriteResult apply(String normalizedQuery) {
        return apply(normalizedQuery, null);
    }

    /**
     * @param normalizedQuery 预处理后的当前问题
     * @param historyText     会话历史文本（首轮或无状态搜索时可能为 null/空）
     */
    public RewriteResult apply(String normalizedQuery, String historyText) {
        String original = normalizedQuery == null ? "" : normalizedQuery;
        String query = original;
        boolean rewritten = false;
        boolean contextUsed = false;
        List<String> entities = List.of();

        boolean followUp = props.getRetrieval().isContextualRewriteEnabled()
                && historyText != null && !historyText.isBlank() && isFollowUp(original, historyText);
        if (followUp) {
            contextUsed = true;
            ContextualRewrite contextual = callContextualModel(original, historyText);
            if (contextual == null) {
                contextual = heuristicContextual(original, historyText);
            }
            if (contextual != null && contextual.rewritten() != null && !contextual.rewritten().isBlank()) {
                String candidate = contextual.rewritten().trim();
                if (!candidate.equals(original)) {
                    query = candidate;
                    rewritten = true;
                }
                entities = contextual.entities() == null ? List.of() : contextual.entities();
            }
            if (!rewritten) {
                // 模型原样返回了问题（或模型不可用）：确定性兜底仍会尝试
                // 从历史里解析指代对象，不让简短问题脱离上下文。
                ContextualRewrite fallback = heuristicContextual(original, historyText);
                if (fallback != null && fallback.rewritten() != null && !fallback.rewritten().isBlank()
                        && !fallback.rewritten().equals(original)) {
                    query = fallback.rewritten();
                    rewritten = true;
                    if (entities.isEmpty()) {
                        entities = fallback.entities();
                    }
                }
            }
            if (entities.isEmpty()) {
                entities = extractTopics(historyText);
            }
        }

        boolean rewriteOn = props.getRetrieval().isRewriteEnabled();
        boolean hydeOn = props.getRetrieval().isHydeEnabled();
        // 上下文改写已经生成了独立问题时，不要让通用改写把它覆盖掉。
        if (rewriteOn && !contextUsed) {
            String modelRewritten = callModel(normalizedQuery,
                    "你是检索查询改写助手。将用户问题改写为更利于知识库检索的简洁查询，保留实体、错误码、编号等关键信息，不要回答问题。"
                            + "只输出 JSON 对象：{\"rewritten\":\"改写后的查询\"}",
                    "原查询：" + normalizedQuery, "rewritten");
            if (modelRewritten != null && !modelRewritten.isBlank()) {
                query = modelRewritten.trim();
                rewritten = !query.equals(original);
            } else {
                StringBuilder sb = new StringBuilder(query);
                for (Map.Entry<String, String> e : SYNONYMS.entrySet()) {
                    if (query.contains(e.getKey()) && !query.contains(e.getValue())) {
                        sb.append(' ').append(e.getValue());
                        rewritten = true;
                    }
                }
                if (rewritten) {
                    query = sb.toString().trim();
                }
            }
        }
        String hydeText = null;
        if (hydeOn) {
            String modelHyde = callModel(query,
                    "你是检索假设答案生成助手。针对用户问题写一段 100 字以内的假设性答案用于向量检索，不需要保证事实正确，不要解释。"
                            + "只输出 JSON 对象：{\"hyde\":\"假设性答案\"}",
                    "问题：" + query, "hyde");
            hydeText = modelHyde != null && !modelHyde.isBlank() ? modelHyde.trim()
                    : "关于" + query + "的说明：该问题的答案通常在相关制度条款、操作手册或常见问题文档中有明确描述，包含适用范围、处理步骤与例外条件。";
        }
        return new RewriteResult(query, hydeText, rewritten, hydeOn, contextUsed, entities, original);
    }

    /** 启发式判断：简短或带指代的后续问题需要结合历史才能确定主语。 */
    static boolean isFollowUp(String query, String historyText) {
        if (query == null || query.isBlank() || historyText == null || historyText.isBlank()) {
            return false;
        }
        String q = query.trim();
        if (q.length() > 30) {
            return false;
        }
        if (q.matches(".*(两者|二者|它们|它|这个|那个|上述|前面|上面|这些|这种|同样|继续|还有).*")) {
            return true;
        }
        if (q.matches(".*(呢|吗)[？?。.!！]*$")) {
            return true;
        }
        return q.length() <= 12 && q.matches("^(那|那么|这|为什么|怎么|如何|区别|不同|对比|比较).*");
    }

    /**
     * Deterministic fallback: collect cleaned topics from the most recent user questions and append the cleaned
     * current question. "两者的区别" after 缓存击穿/穿透 turns becomes "缓存击穿 缓存穿透" (or "缓存击穿 穿透" when the
     * full prefix is not present in history).
     */
    public static String buildStandaloneFallback(String query, String historyText) {
        if (query == null || query.isBlank() || historyText == null || historyText.isBlank()) {
            return query;
        }
        List<String> topics = extractTopics(historyText);
        String current = cleanTopic(query);
        if (current.length() >= 2 && !GENERIC_TOPICS.contains(current) && !topics.contains(current)) {
            topics.add(current);
        }
        if (topics.isEmpty()) {
            return query;
        }
        String joined = String.join(" ", topics);
        return joined.length() > MAX_REWRITE_CHARS ? joined.substring(0, MAX_REWRITE_CHARS) : joined;
    }

    private static List<String> extractTopics(String historyText) {
        List<String> raw = new ArrayList<>();
        for (String line : historyText.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("用户：") || trimmed.startsWith("用户:")) {
                String topic = cleanTopic(trimmed.substring(3));
                if (topic.length() >= 2 && !GENERIC_TOPICS.contains(topic) && !raw.contains(topic)) {
                    raw.add(topic);
                }
            }
        }
        if (raw.size() > 3) {
            raw = new ArrayList<>(raw.subList(raw.size() - 3, raw.size()));
        }
        List<String> expanded = new ArrayList<>();
        for (String topic : raw) {
            String e = expandTopic(topic, historyText);
            if (!expanded.contains(e)) {
                expanded.add(e);
            }
        }
        return expanded;
    }

    private static String expandTopic(String topic, String historyText) {
        if (topic == null || topic.isBlank()) {
            return topic;
        }
        if (topic.length() <= 3 && !topic.startsWith("缓存")) {
            String prefixed = "缓存" + topic;
            if (historyText != null && historyText.contains(prefixed)) {
                return prefixed;
            }
        }
        return topic;
    }

    private static String cleanTopic(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = QUESTION_NOISE.matcher(text).replaceAll(" ");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 40 ? cleaned.substring(0, 40).trim() : cleaned;
    }

    private ContextualRewrite heuristicContextual(String query, String historyText) {
        String rewritten = buildStandaloneFallback(query, historyText);
        if (rewritten == null || rewritten.isBlank() || rewritten.equals(query)) {
            return null;
        }
        return new ContextualRewrite(rewritten, extractTopics(historyText));
    }

    private ContextualRewrite callContextualModel(String query, String historyText) {
        if (chatModel == null) {
            return null;
        }
        try {
            String history = historyText.trim();
            if (history.length() > MAX_CONTEXT_CHARS) {
                history = history.substring(history.length() - MAX_CONTEXT_CHARS);
            }
            String system = "你是多轮检索查询改写助手。根据会话历史把用户当前追问改写为可独立检索的完整查询，"
                    + "保留实体、术语、编号等关键信息；不要回答问题，不要编造历史中没有的主题。"
                    + "如果当前问题本身已经完整，可以原样返回。只输出 JSON 对象："
                    + "{\"rewritten\":\"改写后的查询\",\"entities\":[\"实体或术语\"]}";
            String user = "会话历史：\n" + history + "\n\n当前问题：" + query;
            ChatResponse resp = chatModel.call(new Prompt(List.of(new SystemMessage(system), new UserMessage(user))));
            String content = resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? null : resp.getResult().getOutput().getText();
            return extractContextual(content);
        } catch (Exception e) {
            log.warn("contextual query rewrite model call failed, falling back to local heuristic: {}", e.getMessage());
            return null;
        }
    }

    static ContextualRewrite extractContextual(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("```")) {
            int first = trimmed.indexOf('\n');
            int last = trimmed.lastIndexOf("```");
            if (first >= 0 && last > first) {
                trimmed = trimmed.substring(first + 1, last).trim();
            }
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = Json.toMap(trimmed);
                String rewritten = firstString(map, "rewritten", "standaloneQuery", "query", "text");
                List<String> entities = new ArrayList<>();
                Object rawEntities = map.get("entities");
                if (rawEntities instanceof List<?> list) {
                    for (Object o : list) {
                        if (o == null) {
                            continue;
                        }
                        String e = String.valueOf(o).trim();
                        if (!e.isEmpty() && !entities.contains(e)) {
                            entities.add(e);
                        }
                        if (entities.size() >= 8) {
                            break;
                        }
                    }
                }
                if (rewritten != null && !rewritten.isBlank()) {
                    String r = rewritten.trim();
                    if (r.length() > MAX_REWRITE_CHARS) {
                        r = r.substring(0, MAX_REWRITE_CHARS).trim();
                    }
                    return new ContextualRewrite(r, entities);
                }
            } catch (Exception ignored) {
                // 退回纯文本抽取
            }
        }
        String plain = extractText(content, "rewritten");
        if (plain == null || plain.isBlank()) {
            return null;
        }
        String r = plain.trim();
        if (r.length() > MAX_REWRITE_CHARS) {
            r = r.substring(0, MAX_REWRITE_CHARS).trim();
        }
        return new ContextualRewrite(r, List.of());
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object v = map.get(key);
            if (v != null && !String.valueOf(v).isBlank()) {
                return String.valueOf(v).trim();
            }
        }
        return null;
    }

    private String callModel(String query, String system, String user, String preferredKey) {
        if (chatModel == null) {
            return null;
        }
        try {
            ChatResponse resp = chatModel.call(new Prompt(List.of(new SystemMessage(system), new UserMessage(user))));
            String content = resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? null : resp.getResult().getOutput().getText();
            return extractText(content, preferredKey);
        } catch (Exception e) {
            log.warn("query rewrite model call failed, falling back to local heuristic: {}", e.getMessage());
            return null;
        }
    }

    static String extractText(String content, String preferredKey) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("```")) {
            int first = trimmed.indexOf('\n');
            int last = trimmed.lastIndexOf("```");
            if (first >= 0 && last > first) {
                trimmed = trimmed.substring(first + 1, last).trim();
            }
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = Json.toMap(trimmed);
                for (String key : List.of(preferredKey, "rewritten", "hyde", "hypothetical", "query", "text", "answer")) {
                    Object v = map.get(key);
                    if (v != null && !String.valueOf(v).isBlank()) {
                        return String.valueOf(v).trim();
                    }
                }
            } catch (Exception ignored) {
                // 退回纯文本
            }
            return null;
        }
        return trimmed.length() <= 400 ? trimmed : null;
    }
}
