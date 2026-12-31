package com.example.kb.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 轻量 JDBC 辅助类。所有查询都参数化，任何用户可控的值都不会拼进 SQL。
 */
@Repository
public class Db {

    private final JdbcClient jdbc;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public Db(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.jdbcTemplate = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
    }

    /** 执行只读查询，带服务端语句超时（D-15）和行数上限。 */
    public List<Map<String, Object>> rowsWithTimeout(String sql, int timeoutSeconds, int maxRows, Object... params) {
        org.springframework.jdbc.core.ColumnMapRowMapper mapper = new org.springframework.jdbc.core.ColumnMapRowMapper();
        return jdbcTemplate.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(sql);
            ps.setQueryTimeout(Math.max(1, timeoutSeconds));
            ps.setMaxRows(Math.max(1, maxRows));
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps;
        }, mapper);
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    public List<Map<String, Object>> rows(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().listOfRows();
    }

    public Optional<Map<String, Object>> row(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().listOfRows().stream().findFirst();
    }

    public <T> List<T> query(String sql, RowMapper<T> mapper, Object... params) {
        return jdbc.sql(sql).params(params).query(mapper).list();
    }

    public <T> Optional<T> one(String sql, RowMapper<T> mapper, Object... params) {
        return jdbc.sql(sql).params(params).query(mapper).optional();
    }

    public int update(String sql, Object... params) {
        return jdbc.sql(sql).params(params).update();
    }

    public long count(String sql, Object... params) {
        Long value = jdbc.sql(sql).params(params).query(Long.class).optional().orElse(0L);
        return value == null ? 0L : value;
    }

    public static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    public static Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    public static Integer intObj(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    public static Long longObj(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    public static Double doubleObj(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }

    public static Boolean boolObj(ResultSet rs, String col) throws SQLException {
        boolean v = rs.getBoolean(col);
        return rs.wasNull() ? null : v;
    }

    public static String str(ResultSet rs, String col) throws SQLException {
        return rs.getString(col);
    }

    public static List<Object[]> params(List<Object> list) {
        List<Object[]> out = new ArrayList<>();
        for (Object o : list) {
            out.add(new Object[]{o});
        }
        return out;
    }
}
