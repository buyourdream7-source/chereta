package com.chereta.web;

import com.chereta.core.ApiException;
import com.chereta.core.Db;
import com.chereta.core.J;
import com.chereta.core.Validate;
import com.chereta.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

import static com.chereta.core.Rows.*;
import static com.chereta.core.Validate.*;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final Db db;
    private final Auth auth;
    private final PasswordService passwords;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final com.chereta.core.TimeSource time;

    public AuthController(Db db, Auth auth, PasswordService passwords, RateLimiter limiter, AuditService audit, com.chereta.core.TimeSource time) {
        this.db = db; this.auth = auth; this.passwords = passwords; this.limiter = limiter; this.audit = audit; this.time = time;
    }

    static String ip(HttpServletRequest req) {
        String h = req.getHeader("X-Forwarded-For");
        String v = h != null && !h.isEmpty() ? h : req.getRemoteAddr();
        return v.split(",")[0].trim();
    }

    private ResponseEntity<Map<String, Object>> withCookie(Map<String, Object> body, String token, String role) {
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, auth.cookie(token, Auth.sessionHours(role) * 3600)).body(body);
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> b = Validate.body(body);
        String id = str(b.get("identifier"), 1, 60, "bad_login");
        String pw = b.get("password") instanceof String p ? (p.length() > 200 ? p.substring(0, 200) : p) : "";
        limiter.limit("ip:" + ip(req), 40, 15 * 60000L);
        limiter.limit("id:" + id.toLowerCase(), 8, 15 * 60000L);
        String phone = normPhone(id);
        Map<String, Object> u = db.one("SELECT * FROM users WHERE lower(username)=lower(?)", id);
        if (u == null && phone != null) u = db.one("SELECT * FROM users WHERE username=? AND role='bidder'", phone);
        boolean good = passwords.check(pw, u == null ? null : s(u, "pass"));
        if (u == null || !good) throw ApiException.of(401, "bad_login");
        if (!"active".equals(s(u, "status"))) throw ApiException.of(403, "suspended");
        db.run("UPDATE users SET last_login=? WHERE id=?", time.now(), l(u, "id"));
        String token = auth.newSession(u);
        audit.log(u, "login", s(u, "username"));
        return withCookie(J.m("user", J.m("id", l(u, "id"), "username", s(u, "username"), "name", s(u, "name"), "role", s(u, "role"), "mustChange", b(u, "must_change"))), token, s(u, "role"));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest req) {
        auth.endSession(auth.token(req));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, auth.cookie("", 0)).body(J.m("ok", true));
    }

    @PostMapping("/register")
    public ResponseEntity<Map<String, Object>> register(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> b = Validate.body(body);
        limiter.limit("reg:" + ip(req), 15, 3600000L);
        String name = str(b.get("name"), 2, 60, "bad_name");
        String phone = normPhone(b.get("phone"));
        if (phone == null) throw ApiException.bad("bad_phone");
        if (!okPassword(b.get("password"))) throw ApiException.bad("bad_password");
        if (db.exists("SELECT 1 FROM users WHERE lower(username)=lower(?)", phone)) throw ApiException.of(409, "phone_taken");
        String h = passwords.hash((String) b.get("password"));
        long id;
        try {
            id = db.insert("INSERT INTO users(username,name,phone,role,pass,created_at) VALUES(?,?,?,'bidder',?,?)", phone, name, phone, h, time.now());
        } catch (DuplicateKeyException e) {
            throw ApiException.of(409, "phone_taken");
        }
        Map<String, Object> u = db.one("SELECT * FROM users WHERE id=?", id);
        String token = auth.newSession(u);
        audit.log(u, "register", s(u, "username"));
        return withCookie(J.m("user", J.m("id", id, "username", s(u, "username"), "name", s(u, "name"), "role", "bidder")), token, "bidder");
    }

    @PostMapping("/password")
    public Map<String, Object> password(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req);
        Map<String, Object> b = Validate.body(body);
        if (!okPassword(b.get("next"))) throw ApiException.bad("bad_password");
        Object cur = b.get("current");
        if (!passwords.check(cur == null ? "" : String.valueOf(cur), s(user, "pass"))) throw ApiException.of(403, "bad_login");
        String h = passwords.hash((String) b.get("next"));
        db.txv(() -> {
            db.run("UPDATE users SET pass=?,must_change=FALSE WHERE id=?", h, l(user, "id"));
            db.run("DELETE FROM sessions WHERE user_id=? AND token_hash<>?", l(user, "id"), Auth.sha(auth.token(req)));
        });
        audit.log(user, "password.change", s(user, "username"));
        return J.m("ok", true);
    }
}
