package com.chereta.service;

import com.chereta.core.ApiException;
import com.chereta.core.Db;
import com.chereta.core.Rows;
import com.chereta.core.TimeSource;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

/** Cookie sessions ("cs"): random token in the cookie, SHA-256 of it in the database. */
@Service
public class Auth {
    private final Db db;
    private final TimeSource time;
    private final boolean secure;
    private final SecureRandom rnd = new SecureRandom();

    public Auth(Db db, TimeSource time, @Value("${chereta.cookie-secure:0}") String secure) {
        this.db = db; this.time = time;
        this.secure = "1".equals(secure) || "true".equalsIgnoreCase(secure);
    }

    public static String sha(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static long sessionHours(String role) { return "admin".equals(role) ? 12 : 24 * 14; }

    public String token(HttpServletRequest req) {
        Cookie[] cs = req.getCookies();
        if (cs != null) for (Cookie c : cs) if ("cs".equals(c.getName()) && c.getValue() != null && !c.getValue().isEmpty()) return c.getValue();
        return null;
    }

    /** The signed-in user row (plus expires_at) or null. */
    public Map<String, Object> authUser(HttpServletRequest req) {
        String tok = token(req);
        if (tok == null) return null;
        Map<String, Object> r = db.one("SELECT u.*, s.expires_at FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token_hash=?", sha(tok));
        if (r == null || Rows.l(r, "expires_at") < time.now() || !"active".equals(Rows.s(r, "status"))) return null;
        return r;
    }

    public Map<String, Object> need(HttpServletRequest req, String... roles) {
        Map<String, Object> u = authUser(req);
        if (u == null) throw ApiException.of(401, "auth_required");
        if (roles.length > 0 && !java.util.Arrays.asList(roles).contains(Rows.s(u, "role"))) throw ApiException.of(403, "forbidden");
        return u;
    }

    public String newSession(Map<String, Object> user) {
        byte[] b = new byte[32];
        rnd.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        db.run("INSERT INTO sessions(token_hash,user_id,expires_at) VALUES(?,?,?)", sha(token), Rows.l(user, "id"), time.now() + sessionHours(Rows.s(user, "role")) * 3600000L);
        return token;
    }

    public void endSession(String token) { if (token != null) db.run("DELETE FROM sessions WHERE token_hash=?", sha(token)); }

    public String cookie(String token, long maxAgeSeconds) {
        return "cs=" + token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + maxAgeSeconds + (secure ? "; Secure" : "");
    }

    @Scheduled(fixedDelay = 3600000)
    void purgeExpired() { db.run("DELETE FROM sessions WHERE expires_at<?", time.now()); }
}
