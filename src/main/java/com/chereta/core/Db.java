package com.chereta.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Thin helper over JdbcTemplate: the rest of the code reads like the original SQL helpers. */
@Component
public class Db {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public Db(JdbcTemplate jdbc, TransactionTemplate tx) { this.jdbc = jdbc; this.tx = tx; }

    public Map<String, Object> one(String sql, Object... p) {
        List<Map<String, Object>> r = jdbc.queryForList(sql, p);
        return r.isEmpty() ? null : r.get(0);
    }
    public List<Map<String, Object>> all(String sql, Object... p) { return jdbc.queryForList(sql, p); }
    public int run(String sql, Object... p) { return jdbc.update(sql, p); }
    public boolean exists(String sql, Object... p) { return !jdbc.queryForList(sql, p).isEmpty(); }
    public long count(String sql, Object... p) { Long n = jdbc.queryForObject(sql, Long.class, p); return n == null ? 0 : n; }
    /** INSERT ... and return the generated id (the statement must not already contain RETURNING). */
    public long insert(String sql, Object... p) {
        Long id = jdbc.queryForObject(sql + " RETURNING id", Long.class, p);
        return id == null ? 0 : id;
    }
    public long nextval(String seq) { Long n = jdbc.queryForObject("SELECT nextval('" + seq + "')", Long.class); return n == null ? 0 : n; }

    /** Runs fn in a transaction (joins one already open). Any exception rolls back. */
    public <T> T tx(Supplier<T> fn) { return tx.execute(s -> fn.get()); }
    public void txv(Runnable fn) { tx.executeWithoutResult(s -> fn.run()); }
}
