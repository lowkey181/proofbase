package com.example.kb.ingest.validate;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.DocumentType;
import com.example.kb.ingest.FileTypeSniffer;
import com.example.kb.observability.MetricsService;
import org.springframework.stereotype.Component;

/** D-07 上传校验：空文件、大小上限和真实类型检测（D-03）。 */
@Component
public class UploadGate {

    private final KbProperties props;
    private final MetricsService metrics;

    public UploadGate(KbProperties props, MetricsService metrics) {
        this.props = props;
        this.metrics = metrics;
    }

    public DocumentType validate(String filename, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            fail("upload", "empty", ErrorCode.INGEST_EMPTY_FILE, "文件为空");
        }
        long max = props.getIngest().getMaxFileSize().toBytes();
        if (bytes.length > max) {
            fail("upload", "too_large", ErrorCode.INGEST_TOO_LARGE, "文件超过大小限制: " + bytes.length + " > " + max);
        }
        DocumentType declared = DocumentType.fromExtension(filename);
        if (declared == null) {
            fail("upload", "unsupported_declared", ErrorCode.INGEST_UNSUPPORTED_TYPE, "不支持的文件扩展名");
        }
        FileTypeSniffer.SniffResult sniffed = FileTypeSniffer.sniff(bytes, filename);
        if (sniffed.type() == null) {
            String reason = "UNSUPPORTED_TYPE_" + sniffed.kind();
            metrics.gateFailure("upload", reason.toLowerCase());
            throw new KbException(ErrorCode.INGEST_TYPE_MISMATCH,
                    "文件真实内容为 " + sniffed.kind() + "，与声明格式 " + declared + " 不符");
        }
        if (sniffed.type() != declared) {
            metrics.gateFailure("upload", "type_mismatch");
            throw new KbException(ErrorCode.INGEST_TYPE_MISMATCH,
                    "文件真实内容为 " + sniffed.type() + "，与声明格式 " + declared + " 不符");
        }
        return declared;
    }

    private void fail(String gate, String reason, ErrorCode code, String message) {
        metrics.gateFailure(gate, reason);
        throw new KbException(code, message);
    }
}
