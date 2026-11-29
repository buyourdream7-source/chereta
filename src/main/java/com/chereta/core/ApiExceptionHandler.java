package com.chereta.core;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private static ResponseEntity<Map<String, Object>> json(int status, Map<String, Object> body, HttpHeaders extra) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (extra != null) h.putAll(extra);
        return ResponseEntity.status(status).headers(h).body(body);
    }

    private static Map<String, Object> err(String code) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", code);
        return m;
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> api(ApiException e) {
        Map<String, Object> m = err(e.code);
        m.putAll(e.extra);
        HttpHeaders h = new HttpHeaders();
        if ("too_many".equals(e.code)) h.set("Retry-After", String.valueOf(e.extra.getOrDefault("retryAfter", 60)));
        return json(e.status, m, h);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<Map<String, Object>> badJson(Exception e) { return json(400, err("bad_json"), null); }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Map<String, Object>> dup(DuplicateKeyException e) { return json(409, err("conflict"), null); }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<Map<String, Object>> notFound(Exception e) { return json(404, err("not_found"), null); }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> other(Exception e, HttpServletRequest req) {
        log.error("error {} {}", req.getMethod(), req.getRequestURI(), e);
        return json(HttpStatus.INTERNAL_SERVER_ERROR.value(), err("server"), null);
    }
}
