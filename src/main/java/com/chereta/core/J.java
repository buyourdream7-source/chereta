package com.chereta.core;

import java.util.LinkedHashMap;
import java.util.Map;

public final class J {
    private J() {}
    /** Ordered map from key/value pairs, for building JSON responses. */
    public static Map<String, Object> m(Object... kv) {
        Map<String, Object> o = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) o.put(String.valueOf(kv[i]), kv[i + 1]);
        return o;
    }
}
