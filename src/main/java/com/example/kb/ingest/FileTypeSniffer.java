package com.example.kb.ingest;

import com.example.kb.domain.DocumentType;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** D-03：根据魔数/内容判断真实文件类型，不看扩展名或客户端 MIME。 */
public final class FileTypeSniffer {

    private FileTypeSniffer() {
    }

    public record SniffResult(String kind, DocumentType type, String description) {
    }

    public static SniffResult sniff(byte[] bytes, String filename) {
        if (bytes == null || bytes.length == 0) {
            return new SniffResult("EMPTY", null, "empty");
        }
        if (startsWith(bytes, new byte[]{'%', 'P', 'D', 'F', '-'})) {
            return new SniffResult("PDF", DocumentType.PDF, "pdf magic");
        }
        if (startsWith(bytes, new byte[]{'P', 'K', 0x03, 0x04})) {
            String entry = firstZipEntries(bytes);
            if (entry != null && (entry.contains("xl/workbook.xml") || entry.contains("[Content_Types].xml"))) {
                return new SniffResult("EXCEL", DocumentType.EXCEL, "ooxml zip");
            }
            return new SniffResult("ZIP", null, "zip archive");
        }
        if (startsWith(bytes, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})) {
            return new SniffResult("EXCEL", DocumentType.EXCEL, "ole2 workbook");
        }
        if (startsWith(bytes, new byte[]{(byte) 0x89, 'P', 'N', 'G'})
                || startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})
                || startsWith(bytes, new byte[]{'G', 'I', 'F', '8'})
                || startsWith(bytes, new byte[]{'B', 'M'})) {
            return new SniffResult("IMAGE", null, "image magic");
        }
        if (startsWith(bytes, new byte[]{0x4D, 0x5A}) || startsWith(bytes, new byte[]{0x7F, 'E', 'L', 'F'})) {
            return new SniffResult("BINARY", null, "executable magic");
        }
        // 类文本内容：必须是合法 UTF-8（或大部分是可打印 ASCII），且不含 NUL。
        // 4 KiB 采样可能截在多字节 UTF-8 字符中间；解码前去掉末尾不完整序列，
        // 免得被当成替换字符而误判为 BINARY。
        int sampleLen = sampleLength(bytes, 4096);
        for (int i = 0; i < sampleLen; i++) {
            if (bytes[i] == 0) {
                return new SniffResult("BINARY", null, "binary content");
            }
        }
        String text;
        try {
            text = new String(bytes, 0, sampleLen, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return new SniffResult("BINARY", null, "not utf-8");
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String lower = text.toLowerCase(Locale.ROOT).stripLeading();
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.startsWith("<head") || lower.startsWith("<body")) {
            return new SniffResult("HTML", DocumentType.HTML, "html markup");
        }
        if (!looksPrintable(text)) {
            return new SniffResult("BINARY", null, "non printable");
        }
        // 内容确认是文本后，才按扩展名区分具体文本格式
        DocumentType declared = DocumentType.fromExtension(filename);
        if (declared == DocumentType.MARKDOWN) {
            return new SniffResult("TEXT", DocumentType.MARKDOWN, "markdown text");
        }
        if (declared == DocumentType.CSV) {
            return new SniffResult("TEXT", DocumentType.CSV, "csv text");
        }
        return new SniffResult("TEXT", DocumentType.TEXT, "plain text");
    }

    /**
     * 返回要解码的采样长度。文件比采样窗口长且窗口正好截在多字节 UTF-8 字符中间时，
     * 排除末尾不完整的字节；读取完整内容（不截断）时保留原长度，
     * 让解码器照样能报出末尾的非法字节。
     */
    private static int sampleLength(byte[] bytes, int max) {
        int len = Math.min(bytes.length, max);
        if (len == bytes.length || len == 0) {
            return len;
        }
        int i = len - 1;
        int walked = 0;
        while (i >= 0 && (bytes[i] & 0xC0) == 0x80 && walked < 3) {
            i--;
            walked++;
        }
        if (i < 0) {
            return len;
        }
        int lead = bytes[i] & 0xFF;
        int expected;
        if (lead < 0x80) {
            expected = 1;
        } else if ((lead & 0xE0) == 0xC0) {
            expected = 2;
        } else if ((lead & 0xF0) == 0xE0) {
            expected = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            expected = 4;
        } else {
            expected = 1;
        }
        return expected > len - i ? i : len;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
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

    private static String firstZipEntries(byte[] bytes) {
        StringBuilder names = new StringBuilder();
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null && count < 32) {
                names.append(entry.getName()).append(';');
                count++;
            }
        } catch (Exception e) {
            return null;
        }
        return names.toString();
    }

    private static boolean looksPrintable(String text) {
        if (text.isBlank()) {
            return false;
        }
        int printable = 0;
        int total = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\uFFFD') {
                return false;
            }
            if (Character.isWhitespace(c) || !Character.isISOControl(c)) {
                printable++;
            }
            total++;
        }
        return total > 0 && (double) printable / total > 0.95;
    }
}
