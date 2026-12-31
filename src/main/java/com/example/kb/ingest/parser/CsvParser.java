package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.domain.ParsedTable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** CSV 解析器：第一行是表头，每个数据行生成一个键值块和一行结构化表记录。 */
@Component
public class CsvParser implements DocumentParser {

    private static final Pattern UNIT = Pattern.compile("[（(]([^（）()]{1,10})[）)]");
    private static final Pattern NUMBER = Pattern.compile("^-?\\d+(,\\d{3})*(\\.\\d+)?$");

    @Override
    public DocumentType type() {
        return DocumentType.CSV;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        List<List<String>> rows = parseCsv(text);
        String title = stripExtension(filename);
        if (rows.isEmpty()) {
            return new ParsedDocument(title, DocumentType.CSV, List.of(), List.of(), 1, Map.of("parser", "csv"));
        }
        List<String> headers = rows.get(0).stream().map(String::trim).toList();
        List<ParsedBlock> blocks = new ArrayList<>();
        List<Map<String, Object>> tableRows = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.stream().allMatch(String::isBlank)) {
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            StringBuilder sb = new StringBuilder();
            for (int c = 0; c < headers.size(); c++) {
                String col = headers.get(c).isBlank() ? "列" + (c + 1) : headers.get(c);
                String raw = c < row.size() ? row.get(c).trim() : "";
                if (raw.isEmpty()) {
                    continue;
                }
                values.put(col, convert(raw));
                if (sb.length() > 0) {
                    sb.append("；");
                }
                sb.append(col).append(": ").append(raw);
            }
            if (!values.isEmpty()) {
                tableRows.add(values);
                blocks.add(new ParsedBlock("CSV > " + filename, 1, sb.toString()));
            }
        }
        String unit = detectUnit(headers);
        ParsedTable table = new ParsedTable(title, headers, tableRows, unit);
        return new ParsedDocument(title, DocumentType.CSV, blocks, List.of(table), 1, Map.of("parser", "csv", "rows", tableRows.size()));
    }

    public static List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                if (row.stream().anyMatch(s -> !s.isBlank())) {
                    rows.add(row);
                }
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            if (row.stream().anyMatch(s -> !s.isBlank())) {
                rows.add(row);
            }
        }
        return rows;
    }

    static Object convert(String raw) {
        String s = raw.trim();
        if (NUMBER.matcher(s).matches()) {
            String clean = s.replace(",", "");
            try {
                if (clean.contains(".")) {
                    return Double.parseDouble(clean);
                }
                long l = Long.parseLong(clean);
                return l;
            } catch (NumberFormatException ignored) {
                return s;
            }
        }
        return s;
    }

    static String detectUnit(List<String> headers) {
        for (String h : headers) {
            Matcher m = UNIT.matcher(h == null ? "" : h);
            if (m.find()) {
                String g = m.group(1).trim();
                if (g.length() <= 8) {
                    return g;
                }
            }
        }
        return null;
    }

    private String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
