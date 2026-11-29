package com.chereta.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** An error the API reports as {"error": code, ...extra} with an HTTP status. */
public class ApiException extends RuntimeException {
    public final int status;
    public final String code;
    public final Map<String, Object> extra = new LinkedHashMap<>();

    public ApiException(int status, String code, Object... kv) {
        super(code, null, false, false);
        this.status = status;
        this.code = code;
        for (int i = 0; i + 1 < kv.length; i += 2) extra.put(String.valueOf(kv[i]), kv[i + 1]);
    }

    public static ApiException of(int status, String code, Object... kv) { return new ApiException(status, code, kv); }
    public static ApiException bad(String code) { return new ApiException(400, code); }
}
