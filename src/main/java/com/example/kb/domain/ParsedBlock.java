package com.example.kb.domain;

/** 解析器输出的块，带 section_path 和 page_no（D-04）。 */
public record ParsedBlock(String sectionPath, Integer pageNo, String content) {
}
