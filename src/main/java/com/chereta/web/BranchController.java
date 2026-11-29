package com.chereta.web;

import com.chereta.core.*;
import com.chereta.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static com.chereta.core.Rows.*;
import static com.chereta.core.Validate.*;
import static com.chereta.service.SettingsService.num;

/** Orders, entry approval/refunds, complaint replies and profile — used by branches, administrators and (some) bidders. */
@RestController
@RequestMapping("/api")
public class BranchController {
    private final Db db;
    private final Auth auth;
    private final TimeSource time;
    private final SettingsService settings;
    private final AuctionService auction;
    private final AuditService audit;
    private final Realtime realtime;

    public BranchController(Db db, Auth auth, TimeSource time, SettingsService settings, AuctionService auction, AuditService audit, Realtime realtime) {
        this.db = db; this.auth = auth; this.time = time; this.settings = settings; this.auction = auction; this.audit = audit; this.realtime = realtime;
    }

    /** Locks and returns the order; the caller must be inside a transaction. Checks the user may touch it. */
    private Map<String, Object> lockOrder(Map<String, Object> user, String id) {
        Map<String, Object> o = db.one("SELECT * FROM orders WHERE id=? FOR UPDATE", Validate.id(id));
        if (o == null) throw ApiException.of(404, "not_found");
        if ("branch".equals(s(user, "role")) && l(o, "org_id") != l(user, "id")) throw ApiException.of(403, "forbidden");
        if ("bidder".equals(s(user, "role")) && l(o, "buyer_id") != l(user, "id")) throw ApiException.of(403, "forbidden");
        return o;
    }

    @PostMapping("/orders/{id}/approve")
    public Map<String, Object> approve(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Map<String, Object> b = Validate.body(body);
        db.txv(() -> {
            Map<String, Object> o = lockOrder(user, id);
            if (!"awaiting_approval".equals(s(o, "status"))) throw ApiException.of(409, "bad_state");
            Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", s(o, "lot_id"));
            if ("reject".equals(b.get("decision"))) {
                Map<String, Object> e = db.one("SELECT * FROM entries WHERE lot_id=? AND user_id=?", s(lot, "id"), l(o, "buyer_id"));
                if (e != null) db.run("UPDATE entries SET status='refund_due',note='Not approved by the branch manager' WHERE id=?", l(e, "id"));
                auction.offerNext(o, lot, "cancelled", "Winner not approved by the branch manager");
                audit.log(user, "order.reject", s(lot, "id"));
            } else {
                db.run("UPDATE orders SET status='awaiting_payment',due_at=? WHERE id=?", auction.addWork(time.now(), num(settings.all(), "paymentDays", 3)), l(o, "id"));
                db.run("UPDATE lots SET approved_at=? WHERE seq=?", time.now(), l(lot, "seq"));
                audit.log(user, "order.approve", s(lot, "id"));
            }
        });
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @PostMapping("/orders/{id}/extend")
    public Map<String, Object> extend(@PathVariable String id, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "bidder", "branch", "admin");
        db.txv(() -> {
            Map<String, Object> o = lockOrder(user, id);
            if (!"awaiting_payment".equals(s(o, "status")) || b(o, "extended") || l(o, "due_at") <= time.now()) throw ApiException.of(409, "bad_state");
            db.run("UPDATE orders SET due_at=?,extended=TRUE WHERE id=?", auction.addWork(l(o, "due_at"), num(settings.all(), "extendDays", 7)), l(o, "id"));
            audit.log(user, "order.extend", s(o, "lot_id"));
        });
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @PostMapping("/orders/{id}/status")
    public Map<String, Object> status(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Object st = Validate.body(body).get("status");
        if (!List.of("paid", "collected", "defaulted", "unclaimed").contains(st)) throw ApiException.bad("bad_input");
        String want = (String) st;
        String from = switch (want) { case "collected", "unclaimed" -> "paid"; default -> "awaiting_payment"; };
        db.txv(() -> {
            Map<String, Object> o = lockOrder(user, id);
            if (!from.equals(s(o, "status"))) throw ApiException.of(409, "bad_state");
            Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", s(o, "lot_id"));
            if ("paid".equals(want))
                db.run("UPDATE orders SET status='paid',paid_at=?,pickup_by=? WHERE id=?", time.now(), auction.addWork(time.now(), num(settings.all(), "pickupDays", 15)), l(o, "id"));
            else if ("defaulted".equals(want)) auction.forfeitAndOffer(o, lot, "Did not pay", "Winner did not pay");
            else db.run("UPDATE orders SET status=? WHERE id=?", want, l(o, "id"));
            audit.log(user, "order." + want, s(o, "lot_id"));
        });
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- entries ---------- */

    private Map<String, Object> entryFor(Map<String, Object> user, String id) {
        Map<String, Object> e = db.one("SELECT e.*, l.org_id FROM entries e JOIN lots l ON l.id=e.lot_id WHERE e.id=?", Validate.id(id));
        if (e == null) throw ApiException.of(404, "not_found");
        if ("branch".equals(s(user, "role")) && l(e, "org_id") != l(user, "id")) throw ApiException.of(403, "forbidden");
        return e;
    }

    @PostMapping("/entries/{id}/decide")
    public Map<String, Object> decide(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Map<String, Object> b = Validate.body(body);
        Map<String, Object> e = entryFor(user, id);
        if (!"pending".equals(s(e, "status"))) throw ApiException.of(409, "already_decided");
        boolean ok = "approve".equals(b.get("decision"));
        if (!ok && !"reject".equals(b.get("decision"))) throw ApiException.bad("bad_input");
        String note = ok ? null : str(b.get("note") instanceof String n && !n.isBlank() ? n : "Payment or cheque not verified", 1, 200, "bad_input");
        // only decide if still pending (guards against two staff clicking at once)
        int rows = db.run("UPDATE entries SET status=?,note=?,decided_at=?,decided_by=? WHERE id=? AND status='pending'", ok ? "approved" : "rejected", note, time.now(), s(user, "username"), l(e, "id"));
        if (rows == 0) throw ApiException.of(409, "already_decided");
        audit.log(user, ok ? "entry.approve" : "entry.reject", s(e, "lot_id"), "user " + l(e, "user_id"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @PostMapping("/entries/{id}/refund")
    public Map<String, Object> refund(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Object ref = Validate.body(body).get("ref");
        Map<String, Object> e = entryFor(user, id);
        if (!"refund_due".equals(s(e, "status"))) throw ApiException.of(409, "bad_state");
        String r = str(truthy(ref) ? ref : "returned", 1, 60, "bad_input");
        int rows = db.run("UPDATE entries SET status='refunded',refund_ref=? WHERE id=? AND status='refund_due'", r, l(e, "id"));
        if (rows == 0) throw ApiException.of(409, "bad_state");
        audit.log(user, "entry.refund", s(e, "lot_id"), "user " + l(e, "user_id"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @PostMapping("/complaints/{id}/reply")
    public Map<String, Object> reply(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Map<String, Object> c = db.one("SELECT c.*, l.org_id FROM complaints c JOIN lots l ON l.id=c.lot_id WHERE c.id=?", Validate.id(id));
        if (c == null) throw ApiException.of(404, "not_found");
        if ("branch".equals(s(user, "role")) && l(c, "org_id") != l(user, "id")) throw ApiException.of(403, "forbidden");
        db.run("UPDATE complaints SET reply=?,status='answered',replied_at=? WHERE id=?", str(Validate.body(body).get("reply"), 1, 1000, "bad_input"), time.now(), l(c, "id"));
        audit.log(user, "complaint.reply", s(c, "lot_id"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- profile ---------- */

    /** Branch profile fields: JSON key -> {column, max length}. */
    static final Map<String, Object[]> PROFILE_FIELDS = new java.util.LinkedHashMap<>();
    static {
        PROFILE_FIELDS.put("bank", new Object[]{"bank_name", 60});
        PROFILE_FIELDS.put("account", new Object[]{"bank_account", 40});
        PROFILE_FIELDS.put("holder", new Object[]{"bank_holder", 80});
        PROFILE_FIELDS.put("cpo", new Object[]{"cpo_payee", 80});
        PROFILE_FIELDS.put("address", new Object[]{"office_address", 160});
        PROFILE_FIELDS.put("phone", new Object[]{"office_phone", 40});
        PROFILE_FIELDS.put("view", new Object[]{"view_info", 200});
    }

    static void saveProfile(Db db, long id, Map<String, Object> body) {
        for (Map.Entry<String, Object[]> f : PROFILE_FIELDS.entrySet())
            if (body.containsKey(f.getKey()))
                db.run("UPDATE users SET " + f.getValue()[0] + "=? WHERE id=?", str(body.get(f.getKey()), 0, (Integer) f.getValue()[1], "bad_input"), id);
    }

    @PatchMapping("/profile")
    public Map<String, Object> profile(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "bidder", "branch");
        Map<String, Object> b = Validate.body(body);
        db.txv(() -> {
            if ("bidder".equals(s(user, "role"))) {
                if (b.containsKey("tin")) {
                    String v = String.valueOf(b.get("tin")).strip();
                    if (!v.isEmpty() && !v.matches("\\d{10}")) throw ApiException.bad("bad_tin");
                    db.run("UPDATE users SET tin=? WHERE id=?", v, l(user, "id"));
                }
                if (b.containsKey("license")) db.run("UPDATE users SET license=? WHERE id=?", str(b.get("license"), 0, 40, "bad_input"), l(user, "id"));
            } else saveProfile(db, l(user, "id"), b);
        });
        audit.log(user, "profile.update", s(user, "username"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /* ---------- logos ---------- */

    private void setLogo(String owner, Object url) {
        Image d = decodeImage(url, 200_000);
        db.run("INSERT INTO logos(owner,mime,data,updated) VALUES(?,?,?,?) ON CONFLICT (owner) DO UPDATE SET mime=EXCLUDED.mime,data=EXCLUDED.data,updated=EXCLUDED.updated",
                owner, d.mime(), d.data(), time.now());
    }

    @PutMapping("/logo")
    public Map<String, Object> putLogo(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch");
        setLogo(String.valueOf(l(user, "id")), Validate.body(body).get("data"));
        audit.log(user, "logo.set", String.valueOf(l(user, "id")));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    @DeleteMapping("/logo")
    public Map<String, Object> deleteLogo(HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch");
        db.run("DELETE FROM logos WHERE owner=?", String.valueOf(l(user, "id")));
        realtime.notifyChanged();
        return J.m("ok", true);
    }
}
