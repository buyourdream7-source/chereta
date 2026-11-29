package com.chereta.service;

import com.chereta.core.Db;
import com.chereta.core.Rows;
import com.chereta.core.TimeSource;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class AuditService {
    private final Db db;
    private final TimeSource time;
    public AuditService(Db db, TimeSource time) { this.db = db; this.time = time; }

    /** actor may be null (system). */
    public void log(Map<String, Object> actor, String action, String target, String detail) {
        db.run("INSERT INTO audit(ts,actor_id,actor,action,target,detail) VALUES(?,?,?,?,?,?)", time.now(),
                actor == null ? null : Rows.l(actor, "id"), actor == null ? "system" : Rows.s(actor, "username"),
                action, target, detail == null ? null : (detail.length() > 300 ? detail.substring(0, 300) : detail));
    }
    public void log(Map<String, Object> actor, String action, String target) { log(actor, action, target, null); }
}
