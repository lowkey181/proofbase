package com.example.kb.domain;

import java.util.List;
import java.util.Map;

/** 从 Excel/CSV 提取的结构化表（D-05、D-10）。 */
public record ParsedTable(String sheetName, List<String> columns, List<Map<String, Object>> rows, String unit) {
}
