package com.chereta.web;

import com.chereta.core.*;
import com.chereta.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.chereta.core.Rows.*;
import static com.chereta.core.Validate.*;
import static com.chereta.service.AuctionService.DAY;
import static com.chereta.service.SettingsService.num;

/** Lots, bidding, entries (bid security) and complaints. */
@RestController
@RequestMapping("/api")
public class LotController {
    static final List<String> CATS = List.of("vehicle", "machinery", "electronics", "furniture", "power", "parts", "goods", "houses", "battery", "grid");
    static final List<String> SRCS = List.of("uncleared", "seized", "abandoned");
    static final List<String> DUTIES = List.of("incl", "buyer");

    private final Db db;
    private final Auth auth;
    private final TimeSource time;
    private final SettingsService settings;
    private final AuctionService auction;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final Realtime realtime;

    public LotController(Db db, Auth auth, TimeSource time, SettingsService settings, AuctionService auction, RateLimiter limiter, AuditService audit, Realtime realtime) {
        this.db = db; this.auth = auth; this.time = time; this.settings = settings; this.auction = auction; this.limiter = limiter; this.audit = audit; this.realtime = realtime;
    }

    @PostMapping("/lots/{id}/bid")
    public Map<String, Object> bid(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req);
        limiter.limit("bid:" + l(user, "id"), 60, 60000L);
        Map<String, Object> r = auction.placeBid(user, id, Validate.body(body).get("amount"));
        realtime.notifyChanged();
        return r;
    }

    @PostMapping("/lots")
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Map<String, Object> b = Validate.body(body);
        limiter.limit("lot:" + l(user, "id"), 60, 3600000L);
        long orgId = l(user, "id");
        if ("admin".equals(s(user, "role"))) {
            Object o = b.get("orgId");
            Map<String, Object> br = o instanceof Number n ? db.one("SELECT id FROM users WHERE id=? AND role='branch' AND status='active'", n.longValue()) : null;
            if (br == null) throw ApiException.bad("bad_branch");
            orgId = l(br, "id");
        }
        String title = str(b.get("title"), 3, 120, "bad_title");
        String mode = "live".equals(b.get("mode")) ? "live" : "sealed";
        String cat = CATS.contains(b.get("cat")) ? (String) b.get("cat") : fail("bad_input");
        String src = SRCS.contains(b.get("src")) ? (String) b.get("src") : fail("bad_input");
        String duty = DUTIES.contains(b.get("duty")) ? (String) b.get("duty") : fail("bad_input");
        Map<String, String> st = settings.all();
        boolean special = truthy(b.get("special")), repeat = truthy(b.get("repeat"));
        long price = integer(b.get("price"), 1, 100_000_000_000L, "bad_price");
        long step = "live".equals(mode) ? integer(b.get("step"), 1, 10_000_000_000L, "bad_step") : 0;
        long days = integer(b.get("days"), 1, 30, "bad_input");
        long specialMax = num(st, "specialMax", 300000);
        if (special && price > specialMax) throw ApiException.of(400, "special_limit", "max", specialMax);
        boolean enforce = "1".equals(st.get("enforceNotice"));
        long minDays = enforce ? num(st, repeat ? "noticeRepeat" : "noticeFirst", 7) : 1;
        if (days < minDays) throw ApiException.of(400, "notice_short", "min", minDays);
        String view = slice(b.get("view"), 200), descr = slice(b.get("desc"), 1000), ref = slice(b.get("ref"), 60);
        List<Image> photos = new ArrayList<>();
        if (b.get("photos") instanceof List<?> ps) for (int i = 0; i < Math.min(3, ps.size()); i++) photos.add(decodeImage(ps.get(i), 300_000));

        final long org = orgId;
        long now = time.now();
        long endAt = enforce ? auction.addWork(now, days) : now + days * DAY;
        String id = db.tx(() -> {
            long seq = db.nextval("lots_seq");
            String lotId = "CH-" + (4100 + seq);
            db.run("INSERT INTO lots(seq,id,org_id,title,descr,cat,mode,initial,price,step,end_at,src,ref,duty,photos,created_at,special,repeat,view_info) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    seq, lotId, org, title, descr, cat, mode, price, price, step, endAt, src, ref, duty, (long) photos.size(), now, special, repeat, view);
            for (int i = 0; i < photos.size(); i++)
                db.run("INSERT INTO photos(lot_id,idx,mime,data) VALUES(?,?,?,?)", lotId, (long) i, photos.get(i).mime(), photos.get(i).data());
            audit.log(user, "lot.create", lotId, title + ("admin".equals(s(user, "role")) ? " (by admin)" : ""));
            return lotId;
        });
        realtime.notifyChanged();
        return J.m("id", id);
    }

    private static <T> T fail(String code) { throw ApiException.bad(code); }

    @DeleteMapping("/lots/{id}")
    public Map<String, Object> delete(@PathVariable String id, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "branch", "admin");
        Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", id);
        if (lot == null) throw ApiException.of(404, "not_found");
        if ("branch".equals(s(user, "role")) && l(lot, "org_id") != l(user, "id")) throw ApiException.of(403, "forbidden");
        if (!"open".equals(s(lot, "status")) || l(lot, "bidders") > 0) throw ApiException.of(409, "has_bids");
        db.run("DELETE FROM lots WHERE id=?", id);
        audit.log(user, "lot.delete", id, s(lot, "title"));
        realtime.notifyChanged();
        return J.m("ok", true);
    }

    /** A bidder files the documents and bank cheque (CPO) that act as bid security for a lot. */
    @PostMapping("/lots/{id}/entry")
    public Map<String, Object> entry(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "bidder");
        Map<String, Object> b = Validate.body(body);
        limiter.limit("entry:" + l(user, "id"), 30, 3600000L);
        if (auction.banned(user)) throw ApiException.of(403, "banned", "until", l(user, "ban_until"));
        Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", id);
        if (lot == null || !"open".equals(s(lot, "status")) || l(lot, "end_at") <= time.now()) throw ApiException.of(409, "closed");
        Map<String, String> st = settings.all();
        Map<String, Object> r = auction.reqFor(lot, st);
        if ((Boolean) r.get("tin") && !String.valueOf(s(user, "tin")).matches("\\d{10}")) throw ApiException.of(409, "need_tin");
        if ((Boolean) r.get("license") && (s(user, "license") == null || s(user, "license").isEmpty())) throw ApiException.of(409, "need_license");
        Map<String, Object> old = db.one("SELECT * FROM entries WHERE lot_id=? AND user_id=?", id, l(user, "id"));
        if (old != null && !"rejected".equals(s(old, "status"))) throw ApiException.of(409, "entry_exists");
        String docRef = null, cpoNo = null, cpoBank = null, status = "approved";
        if ((Boolean) r.get("doc")) {
            docRef = str(b.get("docRef"), 4, 40, "bad_reference").toUpperCase();
            cpoNo = str(b.get("cpoNo"), 3, 40, "bad_cpo");
            cpoBank = str(b.get("cpoBank"), 2, 60, "bad_cpo");
            if (!Boolean.TRUE.equals(b.get("attest"))) throw ApiException.bad("attest_required");
            if (db.exists("SELECT 1 FROM entries WHERE doc_ref=? AND status<>'rejected'", docRef)) throw ApiException.of(409, "reference_used");
            status = "pending";
        }
        long security = (Long) r.get("security"), now = time.now();
        try {
            if (old != null)
                db.run("UPDATE entries SET doc_ref=?,cpo_no=?,cpo_bank=?,amount=?,attest=TRUE,status=?,note=NULL,created_at=?,decided_at=NULL WHERE id=?",
                        docRef, cpoNo, cpoBank, security, status, now, l(old, "id"));
            else
                db.run("INSERT INTO entries(lot_id,user_id,doc_ref,cpo_no,cpo_bank,amount,attest,status,created_at) VALUES(?,?,?,?,?,?,TRUE,?,?)",
                        id, l(user, "id"), docRef, cpoNo, cpoBank, security, status, now);
        } catch (DuplicateKeyException e) {
            throw ApiException.of(409, "reference_used");
        }
        audit.log(user, "entry.submit", id);
        realtime.notifyChanged();
        return J.m("status", status);
    }

    @PostMapping("/lots/{id}/complaint")
    public Map<String, Object> complaint(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Map<String, Object> user = auth.need(req, "bidder");
        Map<String, Object> b = Validate.body(body);
        limiter.limit("cmp:" + l(user, "id"), 10, 3600000L);
        Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", id);
        if (lot == null || ln(lot, "closed_at") == null) throw ApiException.of(409, "bad_state");
        if (!db.exists("SELECT 1 FROM bids WHERE lot_id=? AND user_id=?", id, l(user, "id"))) throw ApiException.of(403, "forbidden");
        if (time.now() > auction.addWork(l(lot, "closed_at"), num(settings.all(), "complaintDays", 3))) throw ApiException.of(409, "complaint_late");
        db.run("INSERT INTO complaints(lot_id,user_id,body,created_at) VALUES(?,?,?,?)", id, l(user, "id"), str(b.get("body"), 5, 1000, "bad_input"), time.now());
        audit.log(user, "complaint.submit", id);
        realtime.notifyChanged();
        return J.m("ok", true);
    }
}
