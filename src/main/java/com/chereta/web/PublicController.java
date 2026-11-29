package com.chereta.web;

import com.chereta.core.ApiException;
import com.chereta.core.Db;
import com.chereta.core.Validate;
import com.chereta.service.Auth;
import com.chereta.service.Realtime;
import com.chereta.service.StateService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

import static com.chereta.core.Rows.*;

@RestController
@RequestMapping("/api")
public class PublicController {
    private final Db db;
    private final Auth auth;
    private final StateService state;
    private final Realtime realtime;

    public PublicController(Db db, Auth auth, StateService state, Realtime realtime) {
        this.db = db; this.auth = auth; this.state = state; this.realtime = realtime;
    }

    @GetMapping("/state")
    public Map<String, Object> state(HttpServletRequest req) { return state.stateFor(auth.authUser(req)); }

    @GetMapping("/logo/{owner}")
    public ResponseEntity<byte[]> logo(@PathVariable String owner) {
        Map<String, Object> p = db.one("SELECT mime,data FROM logos WHERE owner=?", owner);
        if (p == null) throw ApiException.of(404, "not_found");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(s(p, "mime"))).header("Cache-Control", "public, max-age=604800").body((byte[]) p.get("data"));
    }

    @GetMapping("/photo/{id}/{idx}")
    public ResponseEntity<byte[]> photo(@PathVariable String id, @PathVariable String idx) {
        Map<String, Object> p = db.one("SELECT p.mime,p.data FROM photos p JOIN lots l ON l.id=p.lot_id WHERE p.lot_id=? AND p.idx=?", id, Validate.id(idx));
        if (p == null) throw ApiException.of(404, "not_found");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(s(p, "mime"))).header("Cache-Control", "public, max-age=86400").body((byte[]) p.get("data"));
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() { return realtime.subscribe(); }
}
