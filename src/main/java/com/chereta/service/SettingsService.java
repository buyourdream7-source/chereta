package com.chereta.service;

import com.chereta.core.Db;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class SettingsService {
    public static final Map<String, String> DEFAULTS = new LinkedHashMap<>();
    static {
        String[][] d = {
            {"depositPercent", "5"}, {"docFee", "400"}, {"buyerFeePercent", "0"}, {"paymentDays", "3"}, {"extendDays", "7"},
            {"pickupDays", "15"}, {"complaintDays", "3"}, {"specialMax", "300000"}, {"noLicenceMax", "100000"}, {"noticeFirst", "7"},
            {"noticeRepeat", "5"}, {"enforceNotice", "1"}, {"minBidders", "2"}, {"tieHours", "24"}, {"rentPerDay", "0"}, {"antiSnipeMinutes", "2"},
            {"payInstructions", "Pay the full balance to the branch bank account shown on the lot, then show your receipt at the branch to collect the goods."},
            {"brandName", "Chereta"}, {"supportPhone", ""}, {"supportEmail", ""}, {"supportAddress", ""},
        };
        for (String[] kv : d) DEFAULTS.put(kv[0], kv[1]);
    }

    private final Db db;
    public SettingsService(Db db) { this.db = db; }

    public void ensureDefaults() {
        for (Map.Entry<String, String> e : DEFAULTS.entrySet())
            db.run("INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT (key) DO NOTHING", e.getKey(), e.getValue());
    }

    public Map<String, String> all() {
        Map<String, String> o = new LinkedHashMap<>();
        for (Map<String, Object> r : db.all("SELECT key,value FROM settings")) o.put((String) r.get("key"), (String) r.get("value"));
        return o;
    }

    public void put(String key, String value) {
        db.run("INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT (key) DO UPDATE SET value=EXCLUDED.value", key, value);
    }

    public static long num(Map<String, String> s, String k, long d) {
        String v = s.get(k);
        if (v == null) return d;
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { return d; }
    }
}
