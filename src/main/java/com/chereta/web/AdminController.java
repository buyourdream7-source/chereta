package com.chereta.web;

import com.chereta.core.*;
import com.chereta.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.chereta.core.Rows.*;
import static com.chereta.core.Validate.*;

/** Commission administrator console. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final Db db;
    private final Auth auth;
    private final TimeSource time;
    private final SettingsService settings;
    private final AuctionService auction;
    private final StateService state;
    private final PasswordService passwords;
    private final AuditService audit;
    private final Realtime realtime;

    public AdminController(Db db, Auth auth, TimeSource time, SettingsService settings, AuctionService auction, StateService state, PasswordService passwords, AuditService audit, Realtime realtime) {
        this.db = db; this.auth = auth; this.time = time; this.settings = settings; this.auction = auction; this.state = state; this.passwords = passwords; this.audit = audit; this.realtime = realtime;
    }

    private Map<String, Object> adm(HttpServletRequest req) { return auth.need(req, "admin"); }

    private Map<String, Object> userRow(Map<String, Object> u) {
        String kind = s(u, "kind");
        return J.m("id", l(u, "id"), "username", s(u, "username"), "name", s(u, "name"), "phone", s(u, "phone"), "role", s(u, "role"), "status", s(u, "status"),
                "kind", kind == null || kind.isEmpty() ? "branch" : kind, "logo", u.get("logo") == null ? 0L : l(u, "logo"), "createdAt", l(u, "created_at"), "lastLogin", ln(u, "last_login"),
                "bank", s(u, "bank_name"), "account", s(u, "bank_account"), "holder", s(u, "bank_holder"), "cpo", s(u, "cpo_payee"), "address", s(u, "office_address"),
                "officePhone", s(u, "office_phone"), "view", s(u, "view_info"), "tin", s(u, "tin"), "license", s(u, "license"), "banUntil", l(u, "ban_until") > time.now() ? l(u, "ban_until") : 0L);
    }

    /* ---------- logos ---------- */

    @PutMapping("/logo/{owner}")
    public Map<String, Object> putLogo(@PathVariable String owner, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        if (!"site".equals(owner) && !db.exists("SELECT 1 FROM users WHERE id=? AND role='branch'", Validate.id(owner))) throw ApiException.of(404, "not_found");
        Image d = decodeImage(Validate.body(body).get("data"), 200_000);
        db.run("INSERT INTO logos(owner,mime,data,updated) VALUES(?,?,?,?) ON CONFLICT (owner) DO UPDATE SET mime=EXCLUDED.mime,data=EXCLUDED.data,updated=EXCLUDED.updated", owner, d.mime(), d.data(), time.now());
        audit.log(user, "logo.set", owner);
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @DeleteMapping("/logo/{owner}")
    public Map<String, Object> deleteLogo(@PathVariable String owner, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        db.run("DELETE FROM logos WHERE owner=?", owner);
        audit.log(user, "logo.remove", owner);
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- overview ---------- */

    @GetMapping("/overview")
    public Map<String, Object> overview(HttpServletRequest req) {
        adm(req);
        auction.closeDue();
        return J.m(
            "branches", db.count("SELECT COUNT(*) FROM users WHERE role='branch'"),
            "activeBranches", db.count("SELECT COUNT(*) FROM users WHERE role='branch' AND status='active'"),
            "bidders", db.count("SELECT COUNT(*) FROM users WHERE role='bidder'"),
            "openLots", db.count("SELECT COUNT(*) FROM lots WHERE status='open'"),
            "liveLots", db.count("SELECT COUNT(*) FROM lots WHERE status='open' AND mode='live'"),
            "listedValue", db.count("SELECT COALESCE(SUM(initial),0)::bigint FROM lots WHERE status='open'"),
            "soldLots", db.count("SELECT COUNT(*) FROM lots WHERE status='sold'"),
            "soldValue", db.count("SELECT COALESCE(SUM(final_price),0)::bigint FROM lots WHERE status='sold'"),
            "fees", db.count("SELECT COALESCE(SUM(fee),0)::bigint FROM orders WHERE status IN ('paid','collected')"),
            "feesDue", db.count("SELECT COALESCE(SUM(fee),0)::bigint FROM orders WHERE status='awaiting_payment'"),
            "awaiting", db.count("SELECT COUNT(*) FROM orders WHERE status='awaiting_payment'"),
            "awaitingValue", db.count("SELECT COALESCE(SUM(total),0)::bigint FROM orders WHERE status='awaiting_payment'"),
            "unsold", db.count("SELECT COUNT(*) FROM lots WHERE status='unsold'"),
            "byBranch", db.all("SELECT u.name, u.status, (SELECT COUNT(*) FROM lots WHERE org_id=u.id AND status='open') AS \"open\", "
                + "(SELECT COUNT(*) FROM lots WHERE org_id=u.id AND status='sold') AS sold, (SELECT COALESCE(SUM(final_price),0)::bigint FROM lots WHERE org_id=u.id AND status='sold') AS \"value\" "
                + "FROM users u WHERE u.role='branch' ORDER BY \"value\" DESC, \"open\" DESC, u.name"),
            "closingSoon", db.all("SELECT l.id,l.title,l.end_at,(SELECT name FROM users WHERE id=l.org_id) AS org FROM lots l WHERE l.status='open' ORDER BY l.end_at LIMIT 6"));
    }

    /* ---------- branches ---------- */

    @GetMapping("/branches")
    public Map<String, Object> branches(HttpServletRequest req) {
        adm(req);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> u : db.all("SELECT u.*, COALESCE((SELECT updated FROM logos WHERE owner=CAST(u.id AS TEXT)),0) AS logo, (SELECT COUNT(*) FROM lots WHERE org_id=u.id) AS lots, "
                + "(SELECT COUNT(*) FROM lots WHERE org_id=u.id AND status='open') AS \"open\" FROM users u WHERE role='branch' ORDER BY name")) {
            Map<String, Object> m = userRow(u);
            m.put("lots", l(u, "lots"));
            m.put("open", l(u, "open"));
            out.add(m);
        }
        return J.m("branches", out);
    }

    @PostMapping("/branches")
    public Map<String, Object> createBranch(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        String name = str(b.get("name"), 2, 80, "bad_name"), username = userName(b.get("username"));
        Object pw = truthy(b.get("password")) ? b.get("password") : passwords.generate();
        if (!okPassword(pw)) throw ApiException.bad("bad_password");
        Object k = b.containsKey("kind") ? b.get("kind") : "branch";
        if (!List.of("branch", "organization").contains(k)) throw ApiException.bad("bad_input");
        if (db.exists("SELECT 1 FROM users WHERE lower(username)=lower(?)", username)) throw ApiException.of(409, "username_taken");
        long id;
        try {
            id = db.insert("INSERT INTO users(username,name,role,pass,kind,created_at) VALUES(?,?,'branch',?,?,?)", username, name, passwords.hash((String) pw), k, time.now());
        } catch (DuplicateKeyException e) {
            throw ApiException.of(409, "username_taken");
        }
        audit.log(user, "branch.create", username, name);
        realtime.notifyChanged();
        return J.m("id", id, "username", username, "name", name, "kind", k, "password", pw);
    }

    @PatchMapping("/branches/{id}")
    public Map<String, Object> patchBranch(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        Map<String, Object> br = db.one("SELECT * FROM users WHERE id=? AND role='branch'", Validate.id(id));
        if (br == null) throw ApiException.of(404, "not_found");
        long bid = l(br, "id");
        String uname = s(br, "username");
        Map<String, Object> out = J.m("ok", true);
        // validate everything first so a bad field changes nothing
        String name = b.containsKey("name") ? str(b.get("name"), 2, 80, "bad_name") : null;
        if (b.containsKey("kind") && !List.of("branch", "organization").contains(b.get("kind"))) throw ApiException.bad("bad_input");
        if (b.containsKey("status") && !List.of("active", "suspended").contains(b.get("status"))) throw ApiException.bad("bad_input");
        Object newPw = null;
        if (truthy(b.get("resetPassword"))) {
            newPw = truthy(b.get("password")) ? b.get("password") : passwords.generate();
            if (!okPassword(newPw)) throw ApiException.bad("bad_password");
        }
        final Object pwFinal = newPw;
        db.txv(() -> {
            if (name != null) { db.run("UPDATE users SET name=? WHERE id=?", name, bid); audit.log(user, "branch.rename", uname, name); }
            if (b.containsKey("kind")) { db.run("UPDATE users SET kind=? WHERE id=?", b.get("kind"), bid); audit.log(user, "branch.kind", uname, String.valueOf(b.get("kind"))); }
            BranchController.saveProfile(db, bid, b);
            if (b.containsKey("status")) {
                db.run("UPDATE users SET status=? WHERE id=?", b.get("status"), bid);
                if ("suspended".equals(b.get("status"))) db.run("DELETE FROM sessions WHERE user_id=?", bid);
                audit.log(user, "branch." + b.get("status"), uname);
            }
            if (pwFinal != null) {
                db.run("UPDATE users SET pass=? WHERE id=?", passwords.hash((String) pwFinal), bid);
                db.run("DELETE FROM sessions WHERE user_id=?", bid);
                audit.log(user, "branch.password", uname);
            }
        });
        if (pwFinal != null) out.put("password", pwFinal);
        realtime.notifyChanged();
        return out;
    }

    @DeleteMapping("/branches/{id}")
    public Map<String, Object> deleteBranch(@PathVariable String id, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> br = db.one("SELECT * FROM users WHERE id=? AND role='branch'", Validate.id(id));
        if (br == null) throw ApiException.of(404, "not_found");
        if (db.exists("SELECT 1 FROM lots WHERE org_id=?", l(br, "id"))) throw ApiException.of(409, "has_lots");
        db.run("DELETE FROM users WHERE id=?", l(br, "id"));
        audit.log(user, "branch.delete", s(br, "username"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- users (bidders and administrators) ---------- */

    @GetMapping("/users")
    public Map<String, Object> users(@RequestParam(required = false) String role, HttpServletRequest req) {
        adm(req);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> u : db.all("SELECT u.*, (SELECT COUNT(DISTINCT lot_id) FROM bids WHERE user_id=u.id) AS bids FROM users u WHERE role=? ORDER BY created_at DESC LIMIT 500", "admin".equals(role) ? "admin" : "bidder")) {
            Map<String, Object> m = userRow(u);
            m.put("bids", l(u, "bids"));
            out.add(m);
        }
        return J.m("users", out);
    }

    @PostMapping("/users")
    public Map<String, Object> createAdmin(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        String name = str(b.get("name"), 2, 80, "bad_name"), username = userName(b.get("username"));
        Object pw = truthy(b.get("password")) ? b.get("password") : passwords.generate();
        if (!okPassword(pw)) throw ApiException.bad("bad_password");
        if (db.exists("SELECT 1 FROM users WHERE lower(username)=lower(?)", username)) throw ApiException.of(409, "username_taken");
        long id;
        try {
            id = db.insert("INSERT INTO users(username,name,role,pass,must_change,created_at) VALUES(?,?,'admin',?,TRUE,?)", username, name, passwords.hash((String) pw), time.now());
        } catch (DuplicateKeyException e) {
            throw ApiException.of(409, "username_taken");
        }
        audit.log(user, "admin.create", username);
        return J.m("id", id, "username", username, "name", name, "password", pw);
    }

    @PatchMapping("/users/{id}")
    public Map<String, Object> patchUser(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        Map<String, Object> u = db.one("SELECT * FROM users WHERE id=? AND role IN ('admin','bidder')", Validate.id(id));
        if (u == null) throw ApiException.of(404, "not_found");
        long uid = l(u, "id");
        Map<String, Object> out = J.m("ok", true);
        if (b.containsKey("status")) {
            if (!List.of("active", "suspended").contains(b.get("status"))) throw ApiException.bad("bad_input");
            if (uid == l(user, "id")) throw ApiException.of(409, "self");
        }
        Object newPw = null;
        if (truthy(b.get("resetPassword"))) {
            newPw = truthy(b.get("password")) ? b.get("password") : passwords.generate();
            if (!okPassword(newPw)) throw ApiException.bad("bad_password");
        }
        final Object pwFinal = newPw;
        db.txv(() -> {
            if (b.containsKey("status")) {
                db.run("UPDATE users SET status=? WHERE id=?", b.get("status"), uid);
                if ("suspended".equals(b.get("status"))) db.run("DELETE FROM sessions WHERE user_id=?", uid);
                audit.log(user, "user." + b.get("status"), s(u, "username"));
            }
            if (truthy(b.get("unban"))) {
                db.run("UPDATE users SET ban_until=0 WHERE id=?", uid);
                db.run("DELETE FROM forfeits WHERE user_id=?", uid);
                audit.log(user, "user.unban", s(u, "username"));
            }
            if (pwFinal != null) {
                db.run("UPDATE users SET pass=?,must_change=? WHERE id=?", passwords.hash((String) pwFinal), "admin".equals(s(u, "role")), uid);
                db.run("DELETE FROM sessions WHERE user_id=?", uid);
                audit.log(user, "user.password", s(u, "username"));
            }
        });
        if (pwFinal != null) out.put("password", pwFinal);
        return out;
    }

    /* ---------- lots ---------- */

    @GetMapping("/lots")
    public Map<String, Object> lots(HttpServletRequest req) {
        adm(req);
        auction.closeDue();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : db.all("SELECT l.*, (SELECT name FROM users WHERE id=l.org_id) AS org, (SELECT name FROM users WHERE id=l.winner_id) AS winner FROM lots l ORDER BY l.created_at DESC LIMIT 500"))
            out.add(J.m("id", s(l, "id"), "title", s(l, "title"), "org", s(l, "org"), "mode", s(l, "mode"), "status", s(l, "status"), "initial", l(l, "initial"), "price", l(l, "price"),
                    "finalPrice", ln(l, "final_price"), "bidders", l(l, "bidders"), "end", l(l, "end_at"), "winner", s(l, "winner"), "note", s(l, "note"), "created", l(l, "created_at")));
        return J.m("lots", out);
    }

    @GetMapping("/lots/{id}/bids")
    public Map<String, Object> lotBids(@PathVariable String id, HttpServletRequest req) {
        adm(req);
        return J.m("bids", db.all("SELECT b.amount,b.ref,b.created_at,u.name,u.phone FROM bids b JOIN users u ON u.id=b.user_id WHERE b.lot_id=? ORDER BY b.amount DESC, b.id", id));
    }

    @PostMapping("/lots/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Object reason = Validate.body(body).get("reason");
        String why = str(truthy(reason) ? reason : "Cancelled by the Commission", 1, 200, "bad_input");
        db.txv(() -> {
            Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=? FOR UPDATE", id);
            if (lot == null) throw ApiException.of(404, "not_found");
            if (!"open".equals(s(lot, "status"))) throw ApiException.of(409, "closed");
            db.run("UPDATE lots SET status='cancelled',closed_at=?,note=? WHERE seq=?", time.now(), why, l(lot, "seq"));
            audit.log(user, "lot.cancel", id, why);
        });
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @PostMapping("/lots/{id}/extend")
    public Map<String, Object> extend(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        long h = integer(Validate.body(body).get("hours"), 1, 24 * 30, "bad_input");
        db.txv(() -> {
            Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=? FOR UPDATE", id);
            if (lot == null) throw ApiException.of(404, "not_found");
            if (!"open".equals(s(lot, "status"))) throw ApiException.of(409, "closed");
            db.run("UPDATE lots SET end_at=end_at+? WHERE seq=?", h * 3600000L, l(lot, "seq"));
            audit.log(user, "lot.extend", id, h + " h");
        });
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- orders, entries, complaints ---------- */

    @GetMapping("/orders")
    public Map<String, Object> orders(HttpServletRequest req) {
        adm(req);
        auction.closeDue();
        Map<String, String> s = settings.all();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> o : db.all(StateService.ORDER_SQL + " ORDER BY o.created_at DESC LIMIT 500")) out.add(state.orderOut(o, s));
        return J.m("orders", out);
    }

    @GetMapping({"/orders.csv"})
    public ResponseEntity<byte[]> ordersCsv(HttpServletRequest req) {
        adm(req);
        StringBuilder sb = new StringBuilder("﻿Lot,Title,Branch,Buyer,Buyer phone,Winning bid,Fee,Total,Status,Date");
        for (Map<String, Object> o : db.all(StateService.ORDER_SQL + " ORDER BY o.created_at")) {
            sb.append('\n');
            Object[] cells = {s(o, "lot_id"), s(o, "title"), s(o, "org_name"), s(o, "buyer_name"), s(o, "buyer_phone"), l(o, "amount"), l(o, "fee"), l(o, "total"), s(o, "status"),
                    Instant.ofEpochMilli(l(o, "created_at")).toString().substring(0, 10)};
            for (int i = 0; i < cells.length; i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(String.valueOf(cells[i] == null ? "" : cells[i]).replace("\"", "\"\"")).append('"');
            }
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .header("Content-Disposition", "attachment; filename=\"chereta-orders.csv\"").body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/entries")
    public Map<String, Object> entries(@RequestParam(required = false) String status, HttpServletRequest req) {
        adm(req);
        String q = List.of("pending", "approved", "rejected", "applied", "refund_due", "refunded", "forfeited").contains(status) ? status : "pending";
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : db.all(StateService.ENTRY_SQL + " WHERE e.status=? ORDER BY e.id DESC LIMIT 300", q)) out.add(state.entryOut(e));
        return J.m("entries", out);
    }

    @GetMapping("/complaints")
    public Map<String, Object> complaints(HttpServletRequest req) {
        adm(req);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : db.all(StateService.CMP_SQL + " ORDER BY c.id DESC LIMIT 200")) out.add(state.cmpOut(c));
        return J.m("complaints", out);
    }

    /* ---------- settings, audit, posts ---------- */

    @GetMapping("/settings")
    public Map<String, Object> getSettings(HttpServletRequest req) {
        adm(req);
        Map<String, Object> logo = db.one("SELECT updated FROM logos WHERE owner='site'");
        return J.m("settings", settings.all(), "logo", logo == null ? 0L : l(logo, "updated"));
    }

    private static final Object[][] NUMERIC = {
        {"depositPercent", 0L, 100L}, {"buyerFeePercent", 0L, 50L}, {"paymentDays", 1L, 30L}, {"extendDays", 0L, 30L}, {"pickupDays", 1L, 90L}, {"complaintDays", 1L, 30L},
        {"docFee", 0L, 100000L}, {"specialMax", 0L, 1_000_000_000L}, {"noLicenceMax", 0L, 1_000_000_000L}, {"noticeFirst", 1L, 30L}, {"noticeRepeat", 1L, 30L},
        {"minBidders", 1L, 10L}, {"tieHours", 1L, 240L}, {"rentPerDay", 0L, 10_000_000L}, {"antiSnipeMinutes", 0L, 30L},
    };
    private static final Object[][] TEXT = {
        {"payInstructions", 0, 600}, {"brandName", 1, 40}, {"supportPhone", 0, 40}, {"supportEmail", 0, 80}, {"supportAddress", 0, 160},
    };

    @PutMapping("/settings")
    public Map<String, Object> putSettings(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        Map<String, String> updates = new LinkedHashMap<>();
        for (Object[] r : NUMERIC) if (b.containsKey(r[0])) updates.put((String) r[0], String.valueOf(integer(b.get(r[0]), (Long) r[1], (Long) r[2], "bad_input")));
        if (b.containsKey("enforceNotice")) {
            Object v = b.get("enforceNotice");
            updates.put("enforceNotice", Boolean.TRUE.equals(v) || "1".equals(String.valueOf(v)) && !(v instanceof Boolean) ? "1" : "0");
        }
        for (Object[] r : TEXT) if (b.containsKey(r[0])) updates.put((String) r[0], str(b.get(r[0]), (Integer) r[1], (Integer) r[2], "bad_input"));
        db.txv(() -> updates.forEach(settings::put));
        audit.log(user, "settings.update", "", String.join(",", b.keySet()));
        realtime.notifyChanged();
        return J.m("settings", settings.all());
    }

    @GetMapping("/audit")
    public Map<String, Object> audit(HttpServletRequest req) {
        adm(req);
        return J.m("entries", db.all("SELECT ts,actor,action,target,detail FROM audit ORDER BY id DESC LIMIT 300"));
    }

    @PostMapping("/posts")
    public Map<String, Object> createPost(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        Map<String, Object> b = Validate.body(body);
        String kind = "tender".equals(b.get("kind")) ? "tender" : "news";
        String title = str(b.get("title"), 3, 140, "bad_title"), text = str(b.get("body"), 3, 1500, "bad_input");
        Long org = truthy(b.get("orgId")) ? Long.valueOf(integer(b.get("orgId"), 1, 1_000_000_000L, "bad_input")) : null;
        String ref = slice(b.get("ref"), 60);
        Long closes = truthy(b.get("closesAt")) ? Long.valueOf(integer(b.get("closesAt"), 1, 4_000_000_000_000L, "bad_input")) : null;
        long id = db.insert("INSERT INTO posts(kind,title,body,org_id,ref,closes_at,created_at) VALUES(?,?,?,?,?,?,?)", kind, title, text, org, ref, closes, time.now());
        audit.log(user, "post.create", kind, title);
        realtime.notifyChanged();
        return J.m("id", id);
    }

    @DeleteMapping("/posts/{id}")
    public Map<String, Object> deletePost(@PathVariable String id, HttpServletRequest req) {
        Map<String, Object> user = adm(req);
        db.run("DELETE FROM posts WHERE id=?", Validate.id(id));
        audit.log(user, "post.delete", id);
        realtime.notifyChanged();
        return J.m("ok", true);
    }
}
