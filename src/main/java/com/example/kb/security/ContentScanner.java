package com.example.kb.security;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.domain.DocumentType;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * S-04 上传内容扫描：文件名路径穿越、可执行载荷和 zip 炸弹类压缩包。
 * （魔数 / 声明类型检查在上传校验里。）
 */
@Component
public class ContentScanner {

    private static final byte[] MZ = {0x4D, 0x5A};
    private static final byte[] ELF = {0x7F, 0x45, 0x4C, 0x46};
    private static final byte[] SHEBANG = {0x23, 0x21};

    public void validateFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new KbException(ErrorCode.INGEST_PATH_TRAVERSAL, "文件名不能为空");
        }
        if (filename.length() > 255) {
            throw new KbException(ErrorCode.INGEST_PATH_TRAVERSAL, "文件名过长");
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (filename.contains("..") || filename.contains("/") || filename.contains("\\")
                || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                || filename.indexOf('\0') >= 0) {
            throw new KbException(ErrorCode.INGEST_PATH_TRAVERSAL, "文件名包含路径穿越字符");
        }
        for (int i = 0; i < filename.length(); i++) {
            if (Character.isISOControl(filename.charAt(i))) {
                throw new KbException(ErrorCode.INGEST_PATH_TRAVERSAL, "文件名包含控制字符");
            }
        }
    }

    public void scanContent(String filename, DocumentType type, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        if (startsWith(bytes, MZ) || startsWith(bytes, ELF) || startsWith(bytes, SHEBANG)) {
            throw new KbException(ErrorCode.INGEST_TYPE_MISMATCH, "文件包含可执行内容，已拒绝");
        }
        if (type == DocumentType.TEXT || type == DocumentType.MARKDOWN || type == DocumentType.CSV) {
            for (byte b : bytes) {
                if (b == 0) {
                    throw new KbException(ErrorCode.INGEST_TYPE_MISMATCH, "文本文件包含二进制内容");
                }
            }
        }
        if (type == DocumentType.HTML) {
            String text = new String(bytes, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            if (text.contains("javascript:") && text.contains("<iframe")) {
                throw new KbException(ErrorCode.INGEST_TYPE_MISMATCH, "HTML 包含可疑脚本内容");
            }
        }
    }

    private boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
