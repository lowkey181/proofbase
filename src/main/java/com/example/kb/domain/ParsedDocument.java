package com.example.kb.domain;

import java.util.List;
import java.util.Map;

public record ParsedDocument(String title, DocumentType type, List<ParsedBlock> blocks, List<ParsedTable> tables,
                             int pageCount, Map<String, Object> meta) {
}
