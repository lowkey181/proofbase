package com.example.kb.security;

import com.example.kb.common.Masking;
import com.example.kb.common.TraceContext;
import com.example.kb.repository.OpsRepository;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** S-03 / S-08：每次写操作都写一条 audit_log，失败也写。 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final OpsRepository ops;

    public AuditService(OpsRepository ops) {
        this.ops = ops;
    }

    public void success(String docId, String changeType, Map<String, Object> detail) {
        write(docId, changeType, "SUCCESS", null, detail);
    }

    public void failure(String docId, String changeType, Throwable error, Map<String, Object> detail) {
        String msg = error == null ? null : Masking.mask(error.getMessage());
        write(docId, changeType, "FAILED", msg, detail);
    }

    public void failure(String docId, String changeType, String errorMessage, Map<String, Object> detail) {
        write(docId, changeType, "FAILED", Masking.mask(errorMessage), detail);
    }

    private void write(String docId, String changeType, String result, String errorMessage, Map<String, Object> detail) {
        try {
            String operator = TraceContext.actor().authenticated() ? TraceContext.actor().userId() : "system";
            ops.insertAudit(docId, changeType, operator, result, errorMessage, TraceContext.traceId(), detail);
        } catch (Exception e) {
            log.warn("audit write failed changeType={} docId={} error={}", changeType, docId, Masking.mask(e.getMessage()));
        }
    }
}
