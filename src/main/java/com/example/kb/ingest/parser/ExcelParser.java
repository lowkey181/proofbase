package com.example.kb.ingest.parser;

import com.example.kb.domain.DocumentType;
import com.example.kb.domain.ParsedBlock;
import com.example.kb.domain.ParsedDocument;
import com.example.kb.domain.ParsedTable;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.springframework.stereotype.Component;

/**
 * D-05 Excel 解析器：保留多级表头、合并单元格、sheet 名和单位。
 * 第一个类数据行之前的行都算表头；合并单元格按区域展开。
 */
@Component
public class ExcelParser implements DocumentParser {

    private static final Pattern UNIT = Pattern.compile("[（(]([^（）()]{1,10})[）)]");
    private static final Pattern NUMBER = Pattern.compile("^-?\\d+(,\\d{3})*(\\.\\d+)?$");
    private static final Pattern UNIT_HINT = Pattern.compile("(万元|亿元|元|%|人|件|台|个|次|天|小时|吨|千克|米|分)");

    @Override
    public DocumentType type() {
        return DocumentType.EXCEL;
    }

    @Override
    public ParsedDocument parse(byte[] content, String filename) throws Exception {
        List<ParsedBlock> blocks = new ArrayList<>();
        List<ParsedTable> tables = new ArrayList<>();
        String title = stripExtension(filename);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            DataFormatter formatter = new DataFormatter();
            int sheetCount = wb.getNumberOfSheets();
            for (int si = 0; si < sheetCount; si++) {
                Sheet sheet = wb.getSheetAt(si);
                String sheetName = sheet.getSheetName();
                if (sheet.getPhysicalNumberOfRows() == 0) {
                    continue;
                }
                int firstRow = Math.max(0, sheet.getFirstRowNum());
                int lastRow = sheet.getLastRowNum();
                int maxCols = 0;
                for (int r = firstRow; r <= lastRow; r++) {
                    Row row = sheet.getRow(r);
                    if (row != null) {
                        maxCols = Math.max(maxCols, row.getLastCellNum());
                    }
                }
                if (maxCols <= 0) {
                    continue;
                }
                String[][] grid = new String[lastRow - firstRow + 1][maxCols];
                for (int r = firstRow; r <= lastRow; r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
                    for (int c = 0; c < maxCols; c++) {
                        Cell cell = row.getCell(c);
                        grid[r - firstRow][c] = cell == null ? "" : formatter.formatCellValue(cell).trim();
                    }
                }
                // 展开合并区域
                for (int i = 0; i < sheet.getNumMergedRegions(); i++) {
                    CellRangeAddress region = sheet.getMergedRegion(i);
                    int r0 = Math.max(0, region.getFirstRow() - firstRow);
                    int r1 = Math.min(grid.length - 1, region.getLastRow() - firstRow);
                    int c0 = Math.max(0, region.getFirstColumn());
                    int c1 = Math.min(maxCols - 1, region.getLastColumn());
                    if (r0 >= grid.length || r1 < 0 || c0 >= maxCols) {
                        continue;
                    }
                    String value = grid[r0][c0];
                    for (int r = r0; r <= r1; r++) {
                        for (int c = c0; c <= c1; c++) {
                            if (value != null && !value.isBlank()) {
                                grid[r][c] = value;
                            }
                        }
                    }
                }
                int dataStart = detectDataStart(grid);
                int headerRows = Math.min(dataStart, 5);
                if (headerRows == 0) {
                    headerRows = Math.min(1, grid.length);
                    if (isDataLike(grid[0])) {
                        headerRows = 0; // 确实没有表头 -> 自动生成列名
                    }
                }
                List<String> columns = buildColumns(grid, headerRows, maxCols);
                String unit = detectUnit(sheetName, grid, headerRows, maxCols);
                List<Map<String, Object>> tableRows = new ArrayList<>();
                for (int r = headerRows; r < grid.length; r++) {
                    if (isEmptyRow(grid[r])) {
                        continue;
                    }
                    Map<String, Object> values = new LinkedHashMap<>();
                    StringBuilder sb = new StringBuilder();
                    sb.append("Sheet: ").append(sheetName);
                    if (unit != null) {
                        sb.append("；单位: ").append(unit);
                    }
                    for (int c = 0; c < maxCols; c++) {
                        String raw = grid[r][c] == null ? "" : grid[r][c].trim();
                        if (raw.isEmpty()) {
                            continue;
                        }
                        String col = columns.get(c);
                        values.put(col, convert(raw));
                        sb.append("；").append(col).append(": ").append(raw);
                    }
                    if (!values.isEmpty()) {
                        tableRows.add(values);
                        blocks.add(new ParsedBlock(sheetName, si + 1, sb.toString()));
                    }
                }
                if (!tableRows.isEmpty()) {
                    tables.add(new ParsedTable(sheetName, columns, tableRows, unit));
                }
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("parser", "poi");
            meta.put("sheets", sheetCount);
            return new ParsedDocument(title, DocumentType.EXCEL, blocks, tables, Math.max(1, sheetCount), meta);
        }
    }

    private int detectDataStart(String[][] grid) {
        for (int r = 0; r < grid.length; r++) {
            if (isEmptyRow(grid[r])) {
                continue;
            }
            if (isDataLike(grid[r])) {
                return r;
            }
        }
        return Math.min(1, grid.length);
    }

    private boolean isDataLike(String[] row) {
        int nonEmpty = 0;
        int numeric = 0;
        for (String cell : row) {
            if (cell == null || cell.isBlank()) {
                continue;
            }
            nonEmpty++;
            if (NUMBER.matcher(cell.trim()).matches()) {
                numeric++;
            }
        }
        return nonEmpty > 0 && numeric * 2 >= nonEmpty;
    }

    private List<String> buildColumns(String[][] grid, int headerRows, int maxCols) {
        List<String> columns = new ArrayList<>();
        for (int c = 0; c < maxCols; c++) {
            List<String> parts = new ArrayList<>();
            for (int r = 0; r < headerRows; r++) {
                String v = grid[r][c] == null ? "" : grid[r][c].trim();
                if (v.isEmpty()) {
                    continue;
                }
                if (parts.isEmpty() || !parts.get(parts.size() - 1).equals(v)) {
                    parts.add(v);
                }
            }
            String name = parts.isEmpty() ? "列" + (c + 1) : String.join("/", parts);
            // 列名去重
            String unique = name;
            int suffix = 2;
            while (columns.contains(unique)) {
                unique = name + "#" + suffix++;
            }
            columns.add(unique);
        }
        return columns;
    }

    private String detectUnit(String sheetName, String[][] grid, int headerRows, int maxCols) {
        for (int r = 0; r < headerRows; r++) {
            for (int c = 0; c < maxCols; c++) {
                String v = grid[r][c];
                if (v == null) {
                    continue;
                }
                Matcher m = UNIT.matcher(v);
                if (m.find()) {
                    String g = m.group(1).trim();
                    if (UNIT_HINT.matcher(g).find()) {
                        return g;
                    }
                }
            }
        }
        Matcher sm = Pattern.compile("单位[:：]?\\s*(\\S{1,8})").matcher(sheetName == null ? "" : sheetName);
        if (sm.find()) {
            return sm.group(1);
        }
        return null;
    }

    private boolean isEmptyRow(String[] row) {
        for (String s : row) {
            if (s != null && !s.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private Object convert(String raw) {
        String s = raw.trim();
        if (NUMBER.matcher(s).matches()) {
            String clean = s.replace(",", "");
            try {
                if (clean.contains(".")) {
                    return Double.parseDouble(clean);
                }
                return Long.parseLong(clean);
            } catch (NumberFormatException ignored) {
                return s;
            }
        }
        return s;
    }

    private String stripExtension(String filename) {
        if (filename == null) {
            return "document";
        }
        int idx = filename.lastIndexOf('.');
        return idx > 0 ? filename.substring(0, idx) : filename;
    }
}
