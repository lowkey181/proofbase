package com.example.kb.index.consistency;

import com.example.kb.repository.OutboxRepository;
import java.util.Map;
import org.springframework.stereotype.Service;

/** H-11：外部存储变更作为 outbox 事件与业务写入在同一事务里持久化。 */
@Service
public class OutboxService {

    private final OutboxRepository repo;

    public OutboxService(OutboxRepository repo) {
        this.repo = repo;
    }

    public String enqueue(String aggregateId, String eventType, Map<String, Object> payload) {
        return repo.enqueue(aggregateId, eventType, payload);
    }
}
