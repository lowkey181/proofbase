package com.example.kb.domain;

import java.util.Locale;

public enum DocumentType {
    MARKDOWN("md", "MarkdownParser"),
    PDF("pdf", "PdfParser"),
    HTML("html", "HtmlParser"),
    TEXT("txt", "TextParser"),
    CSV("csv", "CsvParser"),
    EXCEL("xlsx", "ExcelParser");

    private final String extension;
    private final String parserName;

    DocumentType(String extension, String parserName) {
        this.extension = extension;
        this.parserName = parserName;
    }

    public String extension() {
        return extension;
    }

    public String parserName() {
        return parserName;
    }

    public static DocumentType fromExtension(String filename) {
        if (filename == null) {
            return null;
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".markdown") || lower.endsWith(".md")) {
            return MARKDOWN;
        }
        if (lower.endsWith(".pdf")) {
            return PDF;
        }
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return HTML;
        }
        if (lower.endsWith(".txt") || lower.endsWith(".text") || lower.endsWith(".log")) {
            return TEXT;
        }
        if (lower.endsWith(".csv")) {
            return CSV;
        }
        if (lower.endsWith(".xlsx") || lower.endsWith(".xls")) {
            return EXCEL;
        }
        return null;
    }

    public static DocumentType fromName(String name) {
        if (name == null) {
            return null;
        }
        try {
            return DocumentType.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
