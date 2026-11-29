package com.chereta.service;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Server-sent events: tells open browsers "changed" so they reload /api/state (debounced 80 ms). */
@Component
public class Realtime {
    private final Set<SseEmitter> clients = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "chereta-sse"); t.setDaemon(true); return t;
    });

    public Realtime() {
        ex.scheduleWithFixedDelay(() -> broadcast(SseEmitter.event().comment("hb")), 25, 25, TimeUnit.SECONDS);
    }

    public SseEmitter subscribe() {
        SseEmitter e = new SseEmitter(0L);
        clients.add(e);
        e.onCompletion(() -> clients.remove(e));
        e.onTimeout(() -> clients.remove(e));
        e.onError(t -> clients.remove(e));
        try { e.send(SseEmitter.event().reconnectTime(3000).comment("ok")); } catch (IOException | IllegalStateException x) { clients.remove(e); }
        return e;
    }

    /** Safe to call inside a transaction: the signal goes out after commit. */
    public void notifyChanged() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { schedule(); }
            });
        } else schedule();
    }

    private void schedule() {
        if (!pending.compareAndSet(false, true)) return;
        ex.schedule(() -> { pending.set(false); broadcast(SseEmitter.event().data("changed")); }, 80, TimeUnit.MILLISECONDS);
    }

    private void broadcast(SseEmitter.SseEventBuilder ev) {
        for (SseEmitter e : clients) {
            try { e.send(ev); } catch (Exception x) { clients.remove(e); }
        }
    }

    @PreDestroy
    void stop() { for (SseEmitter e : clients) { try { e.complete(); } catch (Exception ignored) {} } clients.clear(); ex.shutdownNow(); }
}
