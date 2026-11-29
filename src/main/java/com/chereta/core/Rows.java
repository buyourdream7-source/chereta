package com.chereta.core;

import java.util.Map;

/** Typed accessors for JDBC rows (Map<String,Object>). */
public final class Rows {
    private Rows() {}
    public static long l(Map<String, Object> r, String k) { Object v = r.get(k); return v == null ? 0L : ((Number) v).longValue(); }
    public static Long ln(Map<String, Object> r, String k) { Object v = r.get(k); return v == null ? null : ((Number) v).longValue(); }
    public static String s(Map<String, Object> r, String k) { Object v = r.get(k); return v == null ? null : v.toString(); }
    public static boolean b(Map<String, Object> r, String k) { Object v = r.get(k); return v != null && (Boolean) v; }
}
