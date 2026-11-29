package com.chereta.service;

import com.chereta.core.Db;
import com.chereta.core.J;
import com.chereta.core.TimeSource;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.chereta.core.Rows.*;
import static com.chereta.service.AuctionService.DAY;
import static com.chereta.service.SettingsService.num;

/** Builds the big /api/state payload the website renders from, and the row-to-JSON mappers. */
@Service
public class StateService {
    public static final String ENTRY_SQL = "SELECT e.*, l.title, l.org_id, (SELECT name FROM users WHERE id=l.org_id) AS org_name, u.name AS bidder_name, u.phone AS bidder_phone, u.tin, u.license "
            + "FROM entries e JOIN lots l ON l.id=e.lot_id JOIN users u ON u.id=e.user_id";
    public static final String CMP_SQL = "SELECT c.*, l.title, (SELECT name FROM users WHERE id=c.user_id) AS by_name FROM complaints c JOIN lots l ON l.id=c.lot_id";
    public static final String ORDER_SQL = "SELECT o.*, l.title, (SELECT name FROM users WHERE id=o.org_id) AS org_name, (SELECT name FROM users WHERE id=o.buyer_id) AS buyer_name, "
            + "(SELECT phone FROM users WHERE id=o.buyer_id) AS buyer_phone FROM orders o JOIN lots l ON l.id=o.lot_id";

    private final Db db;
    private final TimeSource time;
    private final SettingsService settings;
    private final AuctionService auction;

    public StateService(Db db, TimeSource time, SettingsService settings, AuctionService auction) {
        this.db = db; this.time = time; this.settings = settings; this.auction = auction;
    }

    /* ---------- mappers ---------- */

    public Map<String, Object> entryOut(Map<String, Object> e) {
        return J.m("id", l(e, "id"), "lotId", s(e, "lot_id"), "title", s(e, "title"), "bidder", s(e, "bidder_name"), "phone", s(e, "bidder_phone"), "tin", s(e, "tin"),
                "license", s(e, "license"), "docRef", s(e, "doc_ref"), "cpoNo", s(e, "cpo_no"), "cpoBank", s(e, "cpo_bank"), "amount", l(e, "amount"), "status", s(e, "status"),
                "note", s(e, "note"), "at", l(e, "created_at"), "refundRef", s(e, "refund_ref"), "branch", s(e, "org_name"));
    }

    public Map<String, Object> cmpOut(Map<String, Object> c) {
        return J.m("id", l(c, "id"), "lotId", s(c, "lot_id"), "title", s(c, "title"), "by", s(c, "by_name"), "body", s(c, "body"), "at", l(c, "created_at"),
                "status", s(c, "status"), "reply", s(c, "reply"), "repliedAt", ln(c, "replied_at"));
    }

    public Map<String, Object> orgOut(Map<String, Object> r) {
        String kind = s(r, "kind");
        return J.m("id", l(r, "id"), "name", s(r, "name"), "kind", kind == null || kind.isEmpty() ? "branch" : kind, "logo", r.get("logo") == null ? 0L : l(r, "logo"),
                "bank", s(r, "bank_name"), "account", s(r, "bank_account"), "holder", s(r, "bank_holder"), "cpo", s(r, "cpo_payee"), "address", s(r, "office_address"),
                "phone", s(r, "office_phone"), "view", s(r, "view_info"));
    }

    public Map<String, Object> orderOut(Map<String, Object> o, Map<String, String> s) {
        long now = time.now();
        long pickup = l(o, "pickup_by");
        long rent = "paid".equals(s(o, "status")) && pickup > 0 && now > pickup ? (long) Math.ceil((now - pickup) / (double) DAY) * num(s, "rentPerDay", 0) : 0;
        return J.m("id", l(o, "id"), "lotId", s(o, "lot_id"), "title", s(o, "title"), "amount", l(o, "amount"), "fee", l(o, "fee"), "deposit", l(o, "deposit"), "total", l(o, "total"),
                "balance", Math.max(0, l(o, "total") - l(o, "deposit")), "status", s(o, "status"), "dueAt", l(o, "due_at"), "createdAt", l(o, "created_at"), "paidAt", ln(o, "paid_at"),
                "pickupBy", pickup, "extended", b(o, "extended"), "note", s(o, "note") == null ? "" : s(o, "note"), "rent", rent, "branch", s(o, "org_name"),
                "buyer", s(o, "buyer_name"), "buyerPhone", s(o, "buyer_phone"));
    }

    /** Stable 4-digit label so other bidders see "Bidder ••1234" instead of a name. */
    private static String mask(long uid, String lotId) {
        String h = Auth.sha(uid + ":" + lotId);
        return String.valueOf(1000 + Long.parseLong(h.substring(0, 6), 16) % 9000);
    }

    private Map<String, Object> pubLot(Map<String, Object> l, Long meId, Map<String, Map<String, Object>> myBids, Map<String, String> s) {
        boolean live = "live".equals(s(l, "mode"));
        String id = s(l, "id");
        Map<String, Object> o = J.m("id", id, "orgId", l(l, "org_id"), "title", s(l, "title"), "desc", s(l, "descr"), "cat", s(l, "cat"), "mode", s(l, "mode"),
                "initial", l(l, "initial"), "step", l(l, "step"), "bidders", l(l, "bidders"), "end", l(l, "end_at"), "src", s(l, "src"), "ref", s(l, "ref"), "duty", s(l, "duty"),
                "photos", l(l, "photos"), "status", s(l, "status"), "price", live ? l(l, "price") : l(l, "initial"), "special", b(l, "special"), "repeat", b(l, "repeat"),
                "view", s(l, "view_info") == null ? "" : s(l, "view_info"), "security", auction.secNeed(l, s), "tie", l.get("tie_users") != null);
        if (live) {
            List<Map<String, Object>> hist = new ArrayList<>();
            for (Map<String, Object> bd : db.all("SELECT user_id,amount FROM bids WHERE lot_id=? ORDER BY id DESC LIMIT 6", id))
                hist.add(J.m("who", "Bidder ••" + mask(l(bd, "user_id"), id), "amt", l(bd, "amount"), "mine", meId != null && l(bd, "user_id") == meId));
            o.put("hist", hist);
            Long last = ln(l, "last_bidder");
            o.put("leader", meId != null && last != null && last.longValue() == meId.longValue() ? "you" : "other");
        }
        if ("sold".equals(s(l, "status"))) {
            o.put("finalPrice", ln(l, "final_price"));
            Long w = ln(l, "winner_id");
            o.put("youWon", meId != null && w != null && w.longValue() == meId.longValue());
        }
        Map<String, Object> mb = myBids.get(id);
        if (mb != null) o.put("myBid", mb);
        if ("unsold".equals(s(l, "status")) && s(l, "note") != null && !s(l, "note").isEmpty()) o.put("note", s(l, "note"));
        return o;
    }

    public Map<String, Object> publicSettings(Map<String, String> s) {
        Map<String, Object> logo = db.one("SELECT updated FROM logos WHERE owner='site'");
        return J.m("docFee", num(s, "docFee", 400), "depositPercent", num(s, "depositPercent", 5), "buyerFeePercent", num(s, "buyerFeePercent", 0),
                "payInstructions", s.get("payInstructions"), "brandName", s.get("brandName"), "paymentDays", num(s, "paymentDays", 3), "extendDays", num(s, "extendDays", 7),
                "pickupDays", num(s, "pickupDays", 15), "complaintDays", num(s, "complaintDays", 3), "specialMax", num(s, "specialMax", 300000),
                "noLicenceMax", num(s, "noLicenceMax", 100000), "minBidders", num(s, "minBidders", 2), "noticeFirst", num(s, "noticeFirst", 7),
                "noticeRepeat", num(s, "noticeRepeat", 5), "enforceNotice", "1".equals(s.get("enforceNotice")), "rentPerDay", num(s, "rentPerDay", 0),
                "logo", logo == null ? 0L : l(logo, "updated"), "supportPhone", s.getOrDefault("supportPhone", ""), "supportEmail", s.getOrDefault("supportEmail", ""),
                "supportAddress", s.getOrDefault("supportAddress", ""));
    }

    /* ---------- /api/state ---------- */

    public Map<String, Object> stateFor(Map<String, Object> user) {
        auction.closeDue();
        Long meId = user == null ? null : l(user, "id");
        Map<String, String> s = settings.all();

        List<Map<String, Object>> orgs = new ArrayList<>();
        for (Map<String, Object> r : db.all("SELECT u.*, COALESCE((SELECT updated FROM logos WHERE owner=CAST(u.id AS TEXT)),0) AS logo FROM users u WHERE u.role='branch' AND u.status='active' ORDER BY u.kind, u.name"))
            orgs.add(orgOut(r));

        Map<String, Map<String, Object>> myBids = new HashMap<>();
        if (meId != null)
            for (Map<String, Object> bd : db.all("SELECT lot_id, MAX(amount) AS amount, MAX(ref) AS ref FROM bids WHERE user_id=? GROUP BY lot_id", meId))
                myBids.put(s(bd, "lot_id"), J.m("amt", l(bd, "amount"), "ref", s(bd, "ref") == null ? "" : s(bd, "ref")));

        List<Map<String, Object>> lots = new ArrayList<>();
        for (Map<String, Object> l : db.all("SELECT l.* FROM lots l JOIN users u ON u.id=l.org_id WHERE u.status='active' AND l.status<>'cancelled' "
                + "AND (l.status='open' OR l.closed_at>? OR l.id IN (SELECT lot_id FROM bids WHERE user_id=?)) ORDER BY l.end_at", time.now() - 14 * DAY, meId == null ? 0L : meId))
            lots.add(pubLot(l, meId, myBids, s));

        List<Map<String, Object>> posts = db.all("SELECT id,kind,title,body,org_id,ref,closes_at,created_at FROM posts ORDER BY created_at DESC LIMIT 30");

        Map<String, Object> out = J.m("settings", publicSettings(s), "orgs", orgs, "lots", lots, "posts", posts, "now", time.now(), "me", null);
        if (user != null) {
            Map<String, Object> me = J.m("id", l(user, "id"), "username", s(user, "username"), "name", s(user, "name"), "role", s(user, "role"), "mustChange", b(user, "must_change"));
            String role = s(user, "role");
            if ("bidder".equals(role)) {
                me.put("tin", s(user, "tin"));
                me.put("license", s(user, "license"));
                me.put("banUntil", auction.banned(user) ? l(user, "ban_until") : 0L);
                me.put("entries", mapAll(db.all(ENTRY_SQL + " WHERE e.user_id=? ORDER BY e.id DESC", meId), 0, s));
                List<Map<String, Object>> orders = new ArrayList<>();
                for (Map<String, Object> o : db.all(ORDER_SQL + " WHERE o.buyer_id=? ORDER BY o.created_at DESC", meId)) orders.add(orderOut(o, s));
                me.put("orders", orders);
                me.put("complaints", mapAll(db.all(CMP_SQL + " WHERE c.user_id=? ORDER BY c.id DESC", meId), 1, s));
            }
            if ("branch".equals(role)) {
                Map<String, Object> org = orgOut(user);
                org.put("logo", 0L);
                me.putAll(org);
                List<Map<String, Object>> orders = new ArrayList<>();
                for (Map<String, Object> o : db.all(ORDER_SQL + " WHERE o.org_id=? ORDER BY o.created_at DESC", meId)) orders.add(orderOut(o, s));
                me.put("orders", orders);
                me.put("entries", mapAll(db.all(ENTRY_SQL + " WHERE l.org_id=? AND e.status IN ('pending','refund_due') ORDER BY e.id DESC", meId), 0, s));
                me.put("complaints", mapAll(db.all(CMP_SQL + " WHERE l.org_id=? ORDER BY c.id DESC LIMIT 100", meId), 1, s));
            }
            out.put("me", me);
        }
        return out;
    }

    /** kind 0 = entries, 1 = complaints. */
    private List<Map<String, Object>> mapAll(List<Map<String, Object>> rows, int kind, Map<String, String> s) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(kind == 0 ? entryOut(r) : cmpOut(r));
        return out;
    }
}
