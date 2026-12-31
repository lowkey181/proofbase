package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedDocument;

public interface DocumentParser {

    DocumentType type();

    ParsedDocument parse(byte[] content, String filename) throws Exception;
}
