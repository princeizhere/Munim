package com.server.util;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Many rows in one {@code INSERT … VALUES (…), (…)}: one round trip to the database, where saving
 * them through JPA takes one each (their ids are made by the database, so Hibernate can't batch
 * them). Runs in the caller's transaction. A statement takes at most 32,767 values, so a long list
 * goes in parts.
 */
public final class MultiRowInsert {

    /** Values per statement, under the 32,767 a statement can take. */
    private static final int MAX_VALUES = 30_000;

    private MultiRowInsert() {
    }

    /** Binds one row's values, the first at {@code at} (1-based); answers the index after its last. */
    @FunctionalInterface
    public interface Binder<T> {
        int bind(PreparedStatement ps, int at, T row) throws SQLException;
    }

    /** Inserts {@code rows} into {@code table}: {@code columns} are its column names, comma-separated. */
    public static <T> void insert(JdbcTemplate jdbc, String table, String columns, List<T> rows, Binder<T> binder) {
        for (List<T> part : parts(columns, rows)) {
            jdbc.update(sql(table, columns, part.size()), ps -> bind(ps, part, binder));
        }
    }

    /**
     * As {@link #insert}, answering each new row's {@code returning} columns ({@code mapper} reads
     * one row), in no promised order: callers match them up by a value they inserted.
     */
    public static <T, R> List<R> insertReturning(JdbcTemplate jdbc, String table, String columns, List<T> rows,
                                                 Binder<T> binder, String returning, RowMapper<R> mapper) {
        List<R> out = new ArrayList<>(rows.size());
        for (List<T> part : parts(columns, rows)) {
            out.addAll(jdbc.query(sql(table, columns, part.size()) + " RETURNING " + returning,
                    ps -> bind(ps, part, binder), mapper));
        }
        return out;
    }

    private static <T> List<List<T>> parts(String columns, List<T> rows) {
        int width = columns.split(",").length;
        int per = Math.max(1, MAX_VALUES / width);
        List<List<T>> parts = new ArrayList<>();
        for (int from = 0; from < rows.size(); from += per) parts.add(rows.subList(from, Math.min(rows.size(), from + per)));
        return parts;
    }

    private static String sql(String table, String columns, int rows) {
        int width = columns.split(",").length;
        String one = "(" + "?, ".repeat(width - 1) + "?)";
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(table).append(" (").append(columns).append(") VALUES ");
        for (int i = 0; i < rows; i++) sql.append(i == 0 ? "" : ", ").append(one);
        return sql.toString();
    }

    private static <T> void bind(PreparedStatement ps, List<T> rows, Binder<T> binder) throws SQLException {
        int at = 1;
        for (T row : rows) at = binder.bind(ps, at, row);
    }
}
