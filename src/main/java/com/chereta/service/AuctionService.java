package com.chereta.service;

import com.chereta.core.ApiException;
import com.chereta.core.Db;
import com.chereta.core.J;
import com.chereta.core.Rows;
import com.chereta.core.TimeSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.chereta.core.Rows.*;
import static com.chereta.service.SettingsService.num;

/** Auction rules: bidding, closing, winners, forfeits and bans. Ported 1:1 from the Node server. */
@Service
public class AuctionService {
    public static final long DAY = 86_400_000L;
    private static final Logger log = LoggerFactory.getLogger(AuctionService.class);

    private final Db db;
    private final TimeSource time;
    private final SettingsService settings;
    private final AuditService audit;
    private final Realtime realtime;
    private final SecureRandom rnd = new SecureRandom();

    public AuctionService(Db db, TimeSource time, SettingsService settings, AuditService audit, Realtime realtime) {
        this.db = db; this.time = time; this.settings = settings; this.audit = audit; this.realtime = realtime;
    }

    /* ---------- date helpers ---------- */

    /** Adds n working days (Mon-Fri, UTC) to ts. */
    public long addWork(long ts, long n) {
        long t = ts;
        while (n > 0) {
            t += DAY;
            DayOfWeek d = Instant.ofEpochMilli(t).atZone(ZoneOffset.UTC).getDayOfWeek();
            if (d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY) n--;
        }
        return t;
    }

    /** Ethiopian budget year starts 8 July. */
    public static long fyOf(long ts) {
        int y = Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC).getYear();
        long start = LocalDate.of(y, 7, 8).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        return ts >= start ? y : y - 1;
    }

    public boolean banned(Map<String, Object> user) { return l(user, "ban_until") > time.now(); }

    /* ---------- entry requirements ---------- */

    public long secNeed(Map<String, Object> lot, Map<String, String> s) {
        if (b(lot, "special")) return 0;
        return (long) Math.ceil(l(lot, "initial") * (double) num(s, "depositPercent", 5) / 100.0);
    }

    public Map<String, Object> reqFor(Map<String, Object> lot, Map<String, String> s) {
        boolean low = b(lot, "special") && l(lot, "initial") <= num(s, "noLicenceMax", 100000);
        return J.m("security", secNeed(lot, s), "tin", !low, "license", !low && !"vehicle".equals(s(lot, "cat")), "doc", !b(lot, "special"));
    }

    /* ---------- forfeits ---------- */

    private void forfeit(Map<String, Object> o, Map<String, Object> lot, String why) {
        long buyer = l(o, "buyer_id"), now = time.now();
        Map<String, Object> e = db.one("SELECT * FROM entries WHERE lot_id=? AND user_id=?", s(lot, "id"), buyer);
        if (e != null) db.run("UPDATE entries SET status='forfeited',note=? WHERE id=?", why, l(e, "id"));
        db.run("INSERT INTO forfeits(user_id,org_id,lot_id,ts,fy) VALUES(?,?,?,?,?)", buyer, l(o, "org_id"), s(lot, "id"), now, fyOf(now));
        if (db.count("SELECT COUNT(*) FROM forfeits WHERE user_id=? AND fy=?", buyer, fyOf(now)) >= 2) {
            db.run("UPDATE users SET ban_until=? WHERE id=?", now + 365 * DAY, buyer);
            audit.log(null, "user.ban", String.valueOf(buyer), "two forfeits in one budget year");
        }
    }

    /** Offer the lot to the next-highest eligible bidder, or end the order. Call inside a transaction. */
    public void offerNext(Map<String, Object> o, Map<String, Object> lot, String finalStatus, String why) {
        Map<String, Object> nxt = db.one(
            "SELECT b.user_id, MAX(b.amount) AS amount FROM bids b JOIN entries e ON e.lot_id=b.lot_id AND e.user_id=b.user_id JOIN users u ON u.id=b.user_id "
            + "WHERE b.lot_id=? AND b.user_id<>? AND e.status IN ('approved','refund_due') AND u.ban_until<=? AND u.status='active' "
            + "GROUP BY b.user_id HAVING MAX(b.amount)<=? ORDER BY MAX(b.amount) DESC LIMIT 1",
            s(lot, "id"), l(o, "buyer_id"), time.now(), l(o, "amount"));
        if (nxt != null) {
            long uid = l(nxt, "user_id"), amount = l(nxt, "amount");
            Map<String, Object> e = db.one("SELECT * FROM entries WHERE lot_id=? AND user_id=?", s(lot, "id"), uid);
            long fee = Math.round(amount * (double) num(settings.all(), "buyerFeePercent", 0) / 100.0);
            db.run("UPDATE entries SET status='applied' WHERE id=?", l(e, "id"));
            db.run("UPDATE orders SET buyer_id=?,amount=?,fee=?,deposit=?,total=?,status='awaiting_approval',due_at=0,extended=FALSE,paid_at=NULL,note=? WHERE id=?",
                    uid, amount, fee, l(e, "amount"), amount + fee, why + " - offered to the next highest bidder", l(o, "id"));
            db.run("UPDATE lots SET winner_id=?,final_price=?,price=? WHERE seq=?", uid, amount, amount, l(lot, "seq"));
            audit.log(null, "order.offer_next", s(lot, "id"), "to user " + uid);
        } else {
            db.run("UPDATE orders SET status=?,note=? WHERE id=?", finalStatus, why, l(o, "id"));
            db.run("UPDATE lots SET status='unsold',note=? WHERE seq=?", why, l(lot, "seq"));
        }
    }

    /** Order-level actions used by the branch endpoints. */
    public void forfeitAndOffer(Map<String, Object> o, Map<String, Object> lot, String forfeitWhy, String offerWhy) {
        forfeit(o, lot, forfeitWhy);
        offerNext(o, lot, "defaulted", offerWhy);
    }

    /* ---------- closing ---------- */

    @Scheduled(fixedDelay = 10000, initialDelay = 10000)
    void scheduledClose() {
        try { closeDue(); } catch (Exception e) { log.error("closeDue failed", e); }
    }

    /** Closes every lot whose time is up and defaults unpaid orders. Safe to call from many threads/instances. */
    public int closeDue() {
        Map<String, String> s = settings.all();
        long t0 = time.now();
        List<Map<String, Object>> due = db.all("SELECT seq FROM lots WHERE status='open' AND end_at<=?", t0);
        for (Map<String, Object> d : due) {
            long seq = l(d, "seq");
            db.txv(() -> closeLot(seq, s, t0));
        }
        int changed = due.size();
        for (Map<String, Object> o : db.all("SELECT id FROM orders WHERE status='awaiting_payment' AND due_at<=?", t0)) {
            long oid = l(o, "id");
            db.txv(() -> {
                Map<String, Object> cur = db.one("SELECT * FROM orders WHERE id=? FOR UPDATE", oid);
                if (cur == null || !"awaiting_payment".equals(s(cur, "status"))) return;
                Map<String, Object> lot = db.one("SELECT * FROM lots WHERE id=?", s(cur, "lot_id"));
                forfeit(cur, lot, "Did not pay in time");
                offerNext(cur, lot, "defaulted", "Winner did not pay in time");
                audit.log(null, "order.defaulted", s(lot, "id"));
            });
            changed++;
        }
        if (changed > 0) realtime.notifyChanged();
        return due.size();
    }

    private void closeLot(long seq, Map<String, String> s, long t0) {
        Map<String, Object> cur = db.one("SELECT * FROM lots WHERE seq=? FOR UPDATE", seq);
        if (cur == null || !"open".equals(s(cur, "status")) || l(cur, "end_at") > t0) return;
        String lotId = s(cur, "id");
        boolean live = "live".equals(s(cur, "mode"));
        String order = live ? "amount DESC, id ASC" : "amount DESC, created_at ASC, id ASC";
        Map<String, Object> win = db.one("SELECT user_id,amount FROM bids WHERE lot_id=? ORDER BY " + order + " LIMIT 1", lotId);
        long n = db.count("SELECT COUNT(DISTINCT user_id) FROM bids WHERE lot_id=?", lotId);
        long minBidders = num(s, "minBidders", 2);

        if (win != null && !b(cur, "special") && n < minBidders) {
            db.run("UPDATE lots SET status='unsold',closed_at=?,note=? WHERE seq=?", t0, "Fewer than " + minBidders + " bidders", seq);
            db.run("UPDATE entries SET status='refund_due' WHERE lot_id=? AND status='approved' AND amount>0", lotId);
            audit.log(null, "lot.unsold", lotId, "too few bidders");
            return;
        }
        if (win != null && "sealed".equals(s(cur, "mode")) && cur.get("tie_users") == null) {
            List<Map<String, Object>> tied = db.all("SELECT user_id FROM bids WHERE lot_id=? AND amount=?", lotId, l(win, "amount"));
            if (tied.size() > 1) {
                StringBuilder ids = new StringBuilder("[");
                for (int i = 0; i < tied.size(); i++) ids.append(i > 0 ? "," : "").append(l(tied.get(i), "user_id"));
                ids.append("]");
                db.run("UPDATE lots SET end_at=?,price=?,tie_users=? WHERE seq=?", t0 + num(s, "tieHours", 24) * 3600000L, l(win, "amount"), ids.toString(), seq);
                audit.log(null, "lot.tie", lotId, tied.size() + " equal bids");
                return;
            }
        }
        if (win != null) {
            long amount = l(win, "amount"), uid = l(win, "user_id");
            long fee = Math.round(amount * (double) num(s, "buyerFeePercent", 0) / 100.0);
            Map<String, Object> e = db.one("SELECT * FROM entries WHERE lot_id=? AND user_id=?", lotId, uid);
            db.run("UPDATE lots SET status='sold',closed_at=?,winner_id=?,final_price=?,price=? WHERE seq=?", t0, uid, amount, amount, seq);
            if (e != null) db.run("UPDATE entries SET status='applied' WHERE id=?", l(e, "id"));
            db.run("UPDATE entries SET status='refund_due' WHERE lot_id=? AND status='approved' AND amount>0 AND user_id<>?", lotId, uid);
            db.run("INSERT INTO orders(lot_id,buyer_id,org_id,amount,fee,deposit,total,status,due_at,created_at) VALUES(?,?,?,?,?,?,?,'awaiting_approval',0,?)",
                    lotId, uid, l(cur, "org_id"), amount, fee, e != null ? l(e, "amount") : 0L, amount + fee, t0);
            audit.log(null, "lot.sold", lotId, "amount " + amount);
        } else {
            db.run("UPDATE lots SET status='unsold',closed_at=? WHERE seq=?", t0, seq);
            audit.log(null, "lot.unsold", lotId);
        }
    }

    /* ---------- bidding ---------- */

    private static Set<Long> tieSet(String json) {
        Set<Long> out = new HashSet<>();
        for (String p : json.replaceAll("[\\[\\]\\s]", "").split(",")) if (!p.isEmpty()) out.add(Long.parseLong(p));
        return out;
    }

    private static long bidAmount(Object v) {
        long x;
        if (v instanceof Integer || v instanceof Long) x = ((Number) v).longValue();
        else if (v instanceof Double d && d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 9e15) x = d.longValue();
        else throw ApiException.bad("bad_amount");
        if (x <= 0 || x > 1_000_000_000_000L) throw ApiException.bad("bad_amount");
        return x;
    }

    public Map<String, Object> placeBid(Map<String, Object> user, String lotId, Object amountRaw) {
        if (!"bidder".equals(s(user, "role"))) throw ApiException.of(403, "bidders_only");
        if (banned(user)) throw ApiException.of(403, "banned", "until", l(user, "ban_until"));
        long uid = l(user, "id");
        return db.tx(() -> {
            Map<String, Object> lot = db.one("SELECT l.*, u.status AS org_status FROM lots l JOIN users u ON u.id=l.org_id WHERE l.id=? FOR UPDATE OF l", lotId);
            if (lot == null || !"active".equals(s(lot, "org_status"))) throw ApiException.of(404, "not_found");
            if (!"open".equals(s(lot, "status")) || l(lot, "end_at") <= time.now()) throw ApiException.of(409, "closed");
            Map<String, Object> en = db.one("SELECT status FROM entries WHERE lot_id=? AND user_id=?", lotId, uid);
            if (en == null || !"approved".equals(s(en, "status"))) throw ApiException.of(402, "entry_required", "entry", en == null ? "none" : s(en, "status"));
            if (lot.get("tie_users") != null && !tieSet(s(lot, "tie_users")).contains(uid)) throw ApiException.of(403, "not_in_tie");
            long amount = bidAmount(amountRaw);
            Map<String, String> s = settings.all();
            long t = time.now();
            long seq = l(lot, "seq");
            if ("live".equals(s(lot, "mode"))) {
                long min = l(lot, "bidders") == 0 ? l(lot, "initial") : l(lot, "price") + l(lot, "step");
                if (amount < min) throw ApiException.of(409, "low_bid", "min", min);
                Long last = ln(lot, "last_bidder");
                if (last != null && last == uid) throw ApiException.of(409, "leading");
                db.run("INSERT INTO bids(lot_id,user_id,amount,created_at) VALUES(?,?,?,?)", lotId, uid, amount, t);
                long snipe = num(s, "antiSnipeMinutes", 2) * 60000L;
                long end = l(lot, "end_at");
                if (snipe > 0 && end - t < snipe) end = t + snipe;
                long n = db.count("SELECT COUNT(DISTINCT user_id) FROM bids WHERE lot_id=?", lotId);
                db.run("UPDATE lots SET price=?,last_bidder=?,bidders=?,end_at=? WHERE seq=?", amount, uid, n, end, seq);
                return J.m("price", amount, "leader", "you", "end", end);
            }
            long floor = lot.get("tie_users") != null ? l(lot, "price") + 1 : l(lot, "initial");
            if (amount < floor) throw ApiException.of(409, "low_bid", "min", floor);
            Map<String, Object> mine = db.one("SELECT id,ref FROM bids WHERE lot_id=? AND user_id=?", lotId, uid);
            String ref;
            if (mine != null) {
                ref = s(mine, "ref");
                db.run("UPDATE bids SET amount=?,created_at=? WHERE id=?", amount, t, l(mine, "id"));
            } else {
                ref = "CH-" + (100000 + rnd.nextInt(900000));
                db.run("INSERT INTO bids(lot_id,user_id,amount,ref,created_at) VALUES(?,?,?,?,?)", lotId, uid, amount, ref, t);
            }
            db.run("UPDATE lots SET bidders=(SELECT COUNT(DISTINCT user_id) FROM bids WHERE lot_id=?) WHERE seq=?", lotId, seq);
            return J.m("ref", ref, "amount", amount);
        });
    }
}
