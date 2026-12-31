package com.example.kb.generation;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.common.TextUtil;
import com.example.kb.config.KbProperties;
import com.example.kb.repository.QueryRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * A-05/A-08 多轮会话持久化与压缩。累计 token 数超过 kb.session.max-context-tokens 时，
 * 较早的轮次压缩成一条存储的摘要（保留引用 id 和证据不足标记），
 * 最近的 kb.session.retain-turns 轮保持原样。
 */
@Service
public class ConversationService {

    private final QueryRepository queryRepo;
    private final KbProperties props;

    public ConversationService(QueryRepository queryRepo, KbProperties props) {
        this.queryRepo = queryRepo;
        this.props = props;
    }

    public record ConversationContext(String conversationId, String historyText, Map<String, Object> summary,
                                      List<Map<String, Object>> recentMessages, boolean compressed) {
    }

    public String ensureConversation(String sessionId, String kbId, Actor actor) {
        if (sessionId == null || sessionId.isBlank()) {
            return queryRepo.createConversation(kbId, actor.userId());
        }
        Map<String, Object> conv = queryRepo.findConversation(sessionId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在"));
        if (conv.get("actor_id") != null && !String.valueOf(conv.get("actor_id")).equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权访问该会话");
        }
        if (kbId != null && conv.get("kb_id") != null && !kbId.equals(String.valueOf(conv.get("kb_id")))) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "会话不属于该知识空间，请新建会话");
        }
        return sessionId;
    }

    public ConversationContext buildContext(String conversationId) {
        List<Map<String, Object>> messages = queryRepo.listMessages(conversationId);
        Map<String, Object> conv = queryRepo.findConversation(conversationId).orElse(null);
        Map<String, Object> summary = new LinkedHashMap<>();
        if (conv != null && conv.get("summary") instanceof String s && !s.isBlank()) {
            summary = Json.toMap(s);
        }
        int retainMessages = Math.max(2, props.getSession().getRetainTurns() * 2);
        int totalTokens = 0;
        for (Map<String, Object> m : messages) {
            totalTokens += m.get("token_count") instanceof Number n ? n.intValue() : TextUtil.estimateTokens(String.valueOf(m.get("content")));
        }
        boolean compressed = false;
        if (totalTokens > props.getSession().getMaxContextTokens() && messages.size() > retainMessages) {
            int split = messages.size() - retainMessages;
            List<Map<String, Object>> older = messages.subList(0, split);
            StringBuilder text = new StringBuilder(summary.get("text") == null ? "" : String.valueOf(summary.get("text")));
            Set<String> citationIds = new LinkedHashSet<>();
            if (summary.get("citations") instanceof List<?> oldCitations) {
                for (Object o : oldCitations) {
                    citationIds.add(String.valueOf(o));
                }
            }
            List<Object> insufficientFlags = new ArrayList<>();
            if (summary.get("insufficientFlags") instanceof List<?> oldFlags) {
                insufficientFlags.addAll(oldFlags);
            }
            for (Map<String, Object> m : older) {
                String role = String.valueOf(m.get("role"));
                String content = String.valueOf(m.get("content"));
                if (text.length() > 0) {
                    text.append("；");
                }
                text.append(role.equals("user") ? "问：" : "答：").append(TextUtil.truncate(content, 80));
                List<?> cits = parseList(m.get("citations_json"));
                for (Object c : cits) {
                    if (c instanceof Map<?, ?> cm && cm.get("chunkId") != null) {
                        citationIds.add(String.valueOf(cm.get("chunkId")));
                    }
                }
                if (content.contains("证据不足")) {
                    insufficientFlags.add(true);
                }
            }
            summary.put("text", TextUtil.truncate(text.toString(), 1200));
            summary.put("citations", new ArrayList<>(citationIds));
            summary.put("insufficientFlags", insufficientFlags);
            summary.put("compressedMessages", older.size());
            queryRepo.updateConversationSummary(conversationId, summary);
            messages = new ArrayList<>(messages.subList(split, messages.size()));
            compressed = true;
        }
        StringBuilder history = new StringBuilder();
        if (summary.get("text") != null && !String.valueOf(summary.get("text")).isBlank()) {
            history.append("摘要：").append(summary.get("text")).append('\n');
            if (summary.get("citations") instanceof List<?> cits && !cits.isEmpty()) {
                history.append("摘要引用：").append(cits).append('\n');
            }
        }
        List<Map<String, Object>> recent = new ArrayList<>();
        for (Map<String, Object> m : messages) {
            String role = String.valueOf(m.get("role"));
            String content = String.valueOf(m.get("content"));
            history.append(role.equals("user") ? "用户：" : "助手：").append(TextUtil.truncate(content, 300)).append('\n');
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", m.get("id"));
            view.put("role", role);
            view.put("content", content);
            view.put("citations", parseList(m.get("citations_json")));
            view.put("createdAt", m.get("created_at"));
            recent.add(view);
        }
        return new ConversationContext(conversationId, history.toString().trim(), summary, recent, compressed);
    }

    public void appendTurn(String conversationId, String query, String answer, List<?> citations, boolean insufficient) {
        queryRepo.setConversationTitleIfBlank(conversationId, TextUtil.truncate(query, 80));
        queryRepo.insertMessage(conversationId, "user", query, List.of(), TextUtil.estimateTokens(query));
        Map<String, Object> answerEnvelope = new LinkedHashMap<>();
        answerEnvelope.put("answer", answer);
        answerEnvelope.put("citations", citations);
        answerEnvelope.put("insufficientEvidence", insufficient);
        queryRepo.insertMessage(conversationId, "assistant", answer, citations, TextUtil.estimateTokens(answer));
        queryRepo.touchConversation(conversationId);
    }

    public Map<String, Object> getConversation(String conversationId, Actor actor) {
        Map<String, Object> conv = queryRepo.findConversation(conversationId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在"));
        if (conv.get("actor_id") != null && !String.valueOf(conv.get("actor_id")).equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权访问该会话");
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Map<String, Object> m : queryRepo.listMessages(conversationId)) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", m.get("id"));
            view.put("role", m.get("role"));
            view.put("content", m.get("content"));
            view.put("citations", parseList(m.get("citations_json")));
            view.put("tokenCount", m.get("token_count"));
            view.put("createdAt", m.get("created_at"));
            messages.add(view);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", conv.get("id"));
        out.put("kbId", conv.get("kb_id"));
        out.put("actorId", conv.get("actor_id"));
        out.put("title", conv.get("title"));
        out.put("summary", conv.get("summary") == null ? null : Json.toMap(String.valueOf(conv.get("summary"))));
        out.put("messages", messages);
        out.put("createdAt", conv.get("created_at"));
        out.put("updatedAt", conv.get("updated_at"));
        return out;
    }

    /** 当前操作人自己的服务端会话列表（可按 kbId 过滤）。 */
    public com.example.kb.common.PageResult<Map<String, Object>> list(String kbId, Actor actor,
                                                                      com.example.kb.common.PageQuery page) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : queryRepo.listConversations(kbId, actor.userId(), page.size(), page.offset())) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.get("id"));
            view.put("kbId", row.get("kb_id"));
            view.put("actorId", row.get("actor_id"));
            view.put("title", row.get("title"));
            view.put("summary", row.get("summary") == null ? null : Json.toMap(String.valueOf(row.get("summary"))));
            view.put("messageCount", row.get("message_count"));
            view.put("createdAt", row.get("created_at"));
            view.put("updatedAt", row.get("updated_at"));
            items.add(view);
        }
        long total = queryRepo.countConversations(kbId, actor.userId());
        return com.example.kb.common.PageResult.of(items, page, total);
    }

    public Map<String, Object> rename(String conversationId, String title, Actor actor) {
        if (title == null || title.isBlank()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "title 不能为空");
        }
        Map<String, Object> conv = queryRepo.findConversation(conversationId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在"));
        if (conv.get("actor_id") != null && !String.valueOf(conv.get("actor_id")).equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权访问该会话");
        }
        queryRepo.renameConversation(conversationId, title.trim());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", conversationId);
        out.put("title", title.trim());
        return out;
    }

    public Map<String, Object> delete(String conversationId, Actor actor) {
        Map<String, Object> conv = queryRepo.findConversation(conversationId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在"));
        if (conv.get("actor_id") != null && !String.valueOf(conv.get("actor_id")).equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权访问该会话");
        }
        queryRepo.deleteConversation(conversationId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", true);
        out.put("id", conversationId);
        return out;
    }

    /** 删掉最后一轮用户/助手消息，避免服务端重新生成时历史重复。 */
    public Map<String, Object> deleteLastTurn(String conversationId, Actor actor) {
        Map<String, Object> conv = queryRepo.findConversation(conversationId)
                .orElseThrow(() -> new KbException(ErrorCode.RESOURCE_NOT_FOUND, "会话不存在"));
        if (conv.get("actor_id") != null && !String.valueOf(conv.get("actor_id")).equals(actor.userId())) {
            throw new KbException(ErrorCode.AUTH_FORBIDDEN, "无权访问该会话");
        }
        List<Map<String, Object>> messages = queryRepo.listMessages(conversationId);
        List<String> removed = new ArrayList<>();
        if (!messages.isEmpty()) {
            int idx = messages.size() - 1;
            Map<String, Object> last = messages.get(idx);
            removed.add(String.valueOf(last.get("id")));
            queryRepo.deleteMessage(String.valueOf(last.get("id")));
            if ("assistant".equals(String.valueOf(last.get("role"))) && idx - 1 >= 0) {
                Map<String, Object> prev = messages.get(idx - 1);
                if ("user".equals(String.valueOf(prev.get("role")))) {
                    removed.add(String.valueOf(prev.get("id")));
                    queryRepo.deleteMessage(String.valueOf(prev.get("id")));
                }
            }
        }
        queryRepo.touchConversation(conversationId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("conversationId", conversationId);
        out.put("deletedMessageIds", removed);
        out.put("deletedCount", removed.size());
        return out;
    }

    private List<?> parseList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw instanceof List<?> l) {
            return l;
        }
        try {
            return Json.toList(String.valueOf(raw));
        } catch (Exception e) {
            return List.of();
        }
    }
}
