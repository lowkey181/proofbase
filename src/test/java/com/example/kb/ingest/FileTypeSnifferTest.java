package com.example.kb.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.kb.domain.DocumentType;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileTypeSnifferTest {

    @Test
    void markdownWithMultiByteCharSplitAt4096BoundaryIsDetectedAsText() {
        // "中" is 3 bytes; 4096 % 3 == 1 so the 4096-byte sample window ends inside a character.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            sb.append('中');
        }
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        FileTypeSniffer.SniffResult result = FileTypeSniffer.sniff(bytes, "notes.md");
        assertEquals(DocumentType.MARKDOWN, result.type());
        assertEquals("TEXT", result.kind());
    }

    @Test
    void chineseMarkdownOfVariousLengthsStaysMarkdown() {
        String base = "# 标题\n\n中文内容，包含标点与 English words。\n";
        for (int repeat = 100; repeat <= 200; repeat++) {
            byte[] bytes = base.repeat(repeat).getBytes(StandardCharsets.UTF_8);
            FileTypeSniffer.SniffResult result = FileTypeSniffer.sniff(bytes, "interview.md");
            assertEquals(DocumentType.MARKDOWN, result.type(), "repeat=" + repeat + " length=" + bytes.length);
        }
    }

    @Test
    void nulByteOrInvalidUtf8IsRejectedAsBinary() {
        byte[] withNul = "正常文本\u0000后续".getBytes(StandardCharsets.UTF_8);
        FileTypeSniffer.SniffResult nul = FileTypeSniffer.sniff(withNul, "a.md");
        assertNull(nul.type());
        assertEquals("BINARY", nul.kind());

        byte[] invalid = new byte[5000];
        for (int i = 0; i < invalid.length; i++) {
            invalid[i] = (byte) 0xFF;
        }
        FileTypeSniffer.SniffResult bad = FileTypeSniffer.sniff(invalid, "a.md");
        assertNull(bad.type());
        assertEquals("BINARY", bad.kind());
    }

    @Test
    void htmlAndPdfMagicTakePrecedence() {
        byte[] html = "<!DOCTYPE html><html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8);
        assertEquals(DocumentType.HTML, FileTypeSniffer.sniff(html, "page.html").type());
        byte[] pdf = "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8);
        assertEquals(DocumentType.PDF, FileTypeSniffer.sniff(pdf, "a.md").type());
    }
}
