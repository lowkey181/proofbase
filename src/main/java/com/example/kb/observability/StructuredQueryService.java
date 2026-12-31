package com.example.kb.observability;

import com.example.kb.common.Actor;
import com.example.kb.common.ErrorCode;
import com.example.kb.common.Json;
import com.example.kb.common.KbException;
import com.example.kb.repository.ContentRepository;
import com.example.kb.repository.Db;
import com.example.kb.security.AclService;
import com.example.kb.security.FilterValueCoercer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * D-10 / D-15 Text2SQL entry: only structured requests (metric, dimension, filter) are accepted. The server builds
 * a parameterized read-only SQL query over the data_table/data_row whitelist, validates every identifier against
 * the table's columns_json, enforces a statement timeout and row limit. Raw SQL is never accepted.
 *
 * <p>Values in data_row.values_json are untyped JSON: numeric cells are stored as JSON numbers and text cells as
 * JSON strings. Every numeric expression is therefore guarded by a numeric-literal regex so a text value ("助理讲师")
 * or a dirty cell ("—") is treated as NULL instead of aborting the whole query with a cast error. Aggregations that
 * only make sense on numbers (SUM/AVG/YOY) reject non-numeric columns up front with a readable validation error;
 * COUNT and MAX/MIN on text columns use their text forms.</p>
 */
@Service
public class StructuredQueryService {

    private static final Set<String> FUNCTIONS = Set.of("SUM", "AVG", "COUNT", "MAX", "MIN", "YOY");
    private static final Set<String> OPERATORS = Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "CONTAINS");
    private static final int MAX_LIMIT = 1000;
    private static final int TIMEOUT_SECONDS = 5;
    private static final int MAX_COLUMN_STATS_CACHE = 20_000;
    /** 数值列接受的纯数字字面量（不带千分位分隔符）。 */
    private static final String NUMERIC_LITERAL_REGEX = "^[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?$";
    private static final Pattern NUMERIC_LITERAL = Pattern.compile(NUMERIC_LITERAL_REGEX);

    private final ContentRepository content;
    private final AclService aclService;
    private final FilterValueCoercer coercer;
    private final Db db;
    /** 按 tableId + column 索引的列统计；data_table/data_row 构建后不可变（每个 revision 新 id）。 */
    private final Map<String, ColumnStats> columnStatsCache = new ConcurrentHashMap<>();

    public StructuredQueryService(ContentRepository content, AclService aclService, FilterValueCoercer coercer, Db db) {
        this.content = content;
        this.aclService = aclService;
        this.coercer = coercer;
        this.db = db;
    }

    public record MetricSpec(String fn, String column, String alias) {
    }

    public record FilterSpec(String column, String op, Object value) {
    }

    /** 非空单元格数与看起来是纯数字的单元格数，查询时用来判断列类型。 */
    record ColumnStats(int nonEmpty, int numeric) {
        boolean empty() {
            return nonEmpty == 0;
        }

        /** 容忍数值列里混入少量脏文本单元格（例如 "—"）。 */
        boolean numericColumn() {
            return nonEmpty > 0 && numeric > 0 && (long) numeric * 2 >= nonEmpty;
        }
    }

    static final class QueryPlan {
        final String sql;
        final List<Object> params;

        QueryPlan(String sql, List<Object> params) {
            this.sql = sql;
            this.params = params;
        }
    }

    /** 结构化查询控制台用的表元数据（列从 columns_json 解析）。 */
    public List<Map<String, Object>> listTables(String kbId, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> t : content.findTablesByKb(kbId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.get("id"));
            m.put("documentId", t.get("document_id"));
            m.put("revisionId", t.get("revision_id"));
            m.put("sheetName", t.get("sheet_name"));
            m.put("columns", Json.toStringList(t.get("columns_json") == null ? "[]" : String.valueOf(t.get("columns_json"))));
            m.put("rowCount", t.get("row_count"));
            m.put("unit", t.get("unit"));
            out.add(m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> execute(String kbId, String tableId, List<MetricSpec> metrics, List<String> dimensions,
                                       List<FilterSpec> filters, Integer limit, Actor actor) {
        aclService.requireReadKb(kbId, actor);
        List<Map<String, Object>> tables = content.findTablesByKb(kbId);
        if (tables.isEmpty()) {
            throw new KbException(ErrorCode.RESOURCE_NOT_FOUND, "该知识空间没有可查询的结构化表");
        }
        Map<String, Object> table = null;
        if (tableId != null && !tableId.isBlank()) {
            for (Map<String, Object> t : tables) {
                if (tableId.equals(String.valueOf(t.get("id")))) {
                    table = t;
                    break;
                }
            }
            if (table == null) {
                throw new KbException(ErrorCode.RESOURCE_NOT_FOUND, "结构化表不存在或不属于该知识空间");
            }
        } else {
            table = tables.get(0);
        }
        String id = String.valueOf(table.get("id"));
        List<String> columns = Json.toStringList(String.valueOf(table.get("columns_json")));
        List<String> dims = dimensions == null ? List.of() : dimensions;
        List<FilterSpec> filterList = filters == null ? List.of() : filters;
        // 过滤值走与检索过滤相同的标量类型转换（H-04）
        for (FilterSpec f : filterList) {
            if (f != null) {
                coercer.coerceValue(f.value());
            }
        }
        int rowLimit = limit == null ? 200 : Math.max(1, Math.min(MAX_LIMIT, limit));
        QueryPlan plan = buildPlan(id, columns, metrics, dims, filterList, rowLimit, column -> columnStats(id, column));
        List<Map<String, Object>> raw = db.rowsWithTimeout(plan.sql, TIMEOUT_SECONDS, rowLimit + 1, plan.params.toArray());
        boolean limited = raw.size() > rowLimit;
        if (limited) {
            raw = new ArrayList<>(raw.subList(0, rowLimit));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean hasYoy = false;
        List<String> metricAliases = new ArrayList<>();
        for (int i = 0; i < metrics.size(); i++) {
            MetricSpec m = metrics.get(i);
            String fn = m.fn().toUpperCase(Locale.ROOT);
            if ("YOY".equals(fn)) {
                hasYoy = true;
            }
            String alias = m.alias() == null || m.alias().isBlank() ? fn.toLowerCase(Locale.ROOT) + "_" + (i + 1) : m.alias();
            metricAliases.add(alias);
        }
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < dims.size(); i++) {
                row.put(dims.get(i), r.get("dim_" + i));
            }
            for (int i = 0; i < metrics.size(); i++) {
                Object value = r.get(metricAliases.get(i).toLowerCase(Locale.ROOT));
                row.put(metricAliases.get(i), value);
            }
            rows.add(row);
        }
        // YOY 基于按时间排好序的周期行计算
        if (hasYoy) {
            for (int mi = 0; mi < metrics.size(); mi++) {
                if (!"YOY".equals(metrics.get(mi).fn().toUpperCase(Locale.ROOT))) {
                    continue;
                }
                String alias = metricAliases.get(mi);
                String yoyKey = alias + "_yoy";
                List<Double> values = new ArrayList<>();
                for (Map<String, Object> row : rows) {
                    Object v = row.get(alias);
                    values.add(v instanceof Number n ? n.doubleValue() : null);
                }
                for (int i = 0; i < rows.size(); i++) {
                    Double cur = values.get(i);
                    int prevIdx = rows.size() > 12 ? i - 12 : i - 1;
                    Double prev = prevIdx >= 0 ? values.get(prevIdx) : null;
                    Double yoy = (cur != null && prev != null && prev != 0.0) ? (cur - prev) / prev * 100.0 : null;
                    rows.get(i).put(yoyKey, yoy);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kbId", kbId);
        out.put("tableId", id);
        out.put("documentId", table.get("document_id"));
        out.put("sheetName", table.get("sheet_name"));
        out.put("unit", table.get("unit"));
        out.put("columns", columns);
        out.put("metrics", metrics);
        out.put("dimensions", dims);
        out.put("filters", filterList);
        out.put("rowCount", rows.size());
        out.put("limited", limited);
        out.put("rows", rows);
        return out;
    }

    /**
     * 为结构化请求构建参数化查询。保持 static/包级可见，
     * 方便对 SQL 生成逻辑做单元测试（文本列不做数值强转、安全数值转换、文本与数值比较）。
     */
    static QueryPlan buildPlan(String tableId, List<String> columns, List<MetricSpec> metrics, List<String> dims,
                               List<FilterSpec> filters, int rowLimit, Function<String, ColumnStats> statsLookup) {
        if (metrics == null || metrics.isEmpty()) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "metrics 不能为空");
        }
        List<String> safeDims = dims == null ? List.of() : dims;
        for (String d : safeDims) {
            validateColumn(d, columns);
        }
        boolean hasYoy = false;
        for (MetricSpec m : metrics) {
            if (m == null) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "指标定义不能为空");
            }
            String fn = m.fn() == null ? "" : m.fn().toUpperCase(Locale.ROOT);
            if (!FUNCTIONS.contains(fn)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "不支持的聚合函数: " + m.fn());
            }
            if ("YOY".equals(fn)) {
                hasYoy = true;
            }
            validateColumn(m.column(), columns);
        }
        if (hasYoy && safeDims.size() != 1) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "YOY 需要且仅支持一个周期维度");
        }
        List<FilterSpec> safeFilters = filters == null ? List.of() : filters;
        for (FilterSpec f : safeFilters) {
            if (f == null) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "过滤条件不能为空");
            }
            validateColumn(f.column(), columns);
            String op = f.op() == null ? "" : f.op().toUpperCase(Locale.ROOT);
            if (!OPERATORS.contains(op)) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "不支持的过滤操作符: " + f.op());
            }
        }
        Map<String, ColumnStats> stats = new HashMap<>();
        Function<String, ColumnStats> statOf = col -> {
            ColumnStats s = stats.get(col);
            if (s == null) {
                s = statsLookup.apply(col);
                if (s == null) {
                    s = new ColumnStats(0, 0);
                }
                stats.put(col, s);
            }
            return s;
        };

        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        List<String> selectParts = new ArrayList<>();
        Set<String> seenAliases = new java.util.LinkedHashSet<>();
        for (int i = 0; i < safeDims.size(); i++) {
            selectParts.add("r.values_json ->> ? AS dim_" + i);
            params.add(safeDims.get(i));
        }
        for (int i = 0; i < metrics.size(); i++) {
            MetricSpec m = metrics.get(i);
            String fn = m.fn().toUpperCase(Locale.ROOT);
            String alias = m.alias() == null || m.alias().isBlank() ? fn.toLowerCase(Locale.ROOT) + "_" + (i + 1) : m.alias();
            if (!alias.matches("^[A-Za-z_][A-Za-z0-9_]{0,63}$")) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "指标别名不合法");
            }
            if (!seenAliases.add(alias.toLowerCase(Locale.ROOT))) {
                throw new KbException(ErrorCode.VALIDATION_FAILED, "指标别名重复: " + alias);
            }
            ColumnStats cs = statOf.apply(m.column());
            String agg;
            if ("COUNT".equals(fn)) {
                // COUNT 永不强转：任何列（文本、数值、混合）都按非空单元格计数。
                agg = "COUNT(NULLIF(btrim(r.values_json ->> ?), ''))";
                params.add(m.column());
            } else if ("SUM".equals(fn) || "AVG".equals(fn) || "YOY".equals(fn)) {
                if (!cs.empty() && !cs.numericColumn()) {
                    throw new KbException(ErrorCode.VALIDATION_FAILED,
                            "列「" + m.column() + "」不是数值列，不能用于 " + fn + " 聚合；请改用 COUNT 或选择数值列");
                }
                String numericExpr = numericExpr(m.column(), params);
                agg = "YOY".equals(fn) ? "SUM(" + numericExpr + ")" : fn + "(" + numericExpr + ")";
            } else {
                // MAX / MIN：数值列用数值语义，文本列按字典序比较。
                if (cs.numericColumn()) {
                    agg = fn + "(" + numericExpr(m.column(), params) + ")";
                } else {
                    agg = fn + "(NULLIF(btrim(r.values_json ->> ?), ''))";
                    params.add(m.column());
                }
            }
            selectParts.add(agg + " AS " + alias);
        }
        sql.append(String.join(", ", selectParts));
        sql.append(" FROM data_row r JOIN data_table t ON t.id = r.table_id WHERE r.table_id = ?");
        params.add(tableId);
        for (FilterSpec f : safeFilters) {
            String op = f.op().toUpperCase(Locale.ROOT);
            String column = f.column();
            if ("CONTAINS".equals(op)) {
                String escaped = String.valueOf(f.value()).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                sql.append(" AND (r.values_json ->> ?) ILIKE ? ESCAPE '\\'");
                params.add(column);
                params.add("%" + escaped + "%");
                continue;
            }
            ColumnStats cs = statOf.apply(column);
            boolean numericColumn = cs.numericColumn();
            if ("EQ".equals(op) || "NE".equals(op)) {
                if (numericColumn) {
                    Double num = numericValue(f.value());
                    if (num == null) {
                        throw new KbException(ErrorCode.VALIDATION_FAILED,
                                "列「" + column + "」是数值列，过滤值「" + f.value() + "」不是有效数字");
                    }
                    sql.append(" AND ").append(numericExpr(column, params)).append("EQ".equals(op) ? " = ?" : " <> ?");
                    params.add(num);
                } else {
                    sql.append(" AND (r.values_json ->> ?) ").append("EQ".equals(op) ? "= ?" : "<> ?");
                    params.add(column);
                    params.add(String.valueOf(f.value()));
                }
            } else {
                String cmp = switch (op) {
                    case "GT" -> ">";
                    case "GTE" -> ">=";
                    case "LT" -> "<";
                    default -> "<=";
                };
                if (numericColumn) {
                    Double num = numericValue(f.value());
                    if (num == null) {
                        throw new KbException(ErrorCode.VALIDATION_FAILED,
                                "列「" + column + "」是数值列，过滤值「" + f.value() + "」不是有效数字");
                    }
                    sql.append(" AND ").append(numericExpr(column, params)).append(" ").append(cmp).append(" ?");
                    params.add(num);
                } else {
                    sql.append(" AND (r.values_json ->> ?) ").append(cmp).append(" ?");
                    params.add(column);
                    params.add(String.valueOf(f.value()));
                }
            }
        }
        if (!safeDims.isEmpty()) {
            // GROUP BY 按 select 列表位置：PostgreSQL 无法在同一个 "values_json ->> ?"
            // 表达式里匹配两个独立的绑定参数，按位置分组既正确又参数安全。
            sql.append(" GROUP BY ");
            List<String> groups = new ArrayList<>();
            for (int i = 0; i < safeDims.size(); i++) {
                groups.add(String.valueOf(i + 1));
            }
            sql.append(String.join(", ", groups));
            sql.append(" ORDER BY ");
            List<String> orders = new ArrayList<>();
            for (int i = 0; i < safeDims.size(); i++) {
                orders.add("dim_" + i);
            }
            sql.append(String.join(", ", orders));
        }
        sql.append(" LIMIT ?");
        params.add(rowLimit + 1);
        return new QueryPlan(sql.toString(), params);
    }

    /**
     * 安全数值转换：只转换纯数字字面量；文本单元格和脏值转成 NULL，
     * 而不是抛 "invalid input syntax for type double precision"。
     */
    private static String numericExpr(String column, List<Object> params) {
        params.add(column);
        params.add(NUMERIC_LITERAL_REGEX);
        params.add(column);
        return "CASE WHEN btrim(r.values_json ->> ?) ~ CAST(? AS text) "
                + "THEN CAST(btrim(r.values_json ->> ?) AS DOUBLE PRECISION) END";
    }

    private static Double numericValue(Object value) {
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            if (NUMERIC_LITERAL.matcher(trimmed).matches()) {
                try {
                    double d = Double.parseDouble(trimmed);
                    return Double.isFinite(d) ? d : null;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private ColumnStats columnStats(String tableId, String column) {
        String key = tableId + '\u0000' + column;
        ColumnStats cached = columnStatsCache.get(key);
        if (cached != null) {
            return cached;
        }
        if (columnStatsCache.size() > MAX_COLUMN_STATS_CACHE) {
            columnStatsCache.clear();
        }
        ColumnStats loaded = loadColumnStats(tableId, column);
        columnStatsCache.put(key, loaded);
        return loaded;
    }

    private ColumnStats loadColumnStats(String tableId, String column) {
        Map<String, Object> row = db.row(
                "SELECT COUNT(*) FILTER (WHERE btrim(COALESCE(r.values_json ->> ?, '')) <> '') AS non_empty, "
                        + "COUNT(*) FILTER (WHERE btrim(COALESCE(r.values_json ->> ?, '')) ~ CAST(? AS text)) AS numeric_count "
                        + "FROM data_row r WHERE r.table_id = ?",
                column, column, NUMERIC_LITERAL_REGEX, tableId).orElse(Map.of());
        return new ColumnStats(asInt(row.get("non_empty")), asInt(row.get("numeric_count")));
    }

    private static int asInt(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static void validateColumn(String column, List<String> columns) {
        if (column == null || column.isBlank() || !columns.contains(column)) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "列不在白名单中: " + column);
        }
    }
}
