package com.chereta.core;

import org.springframework.stereotype.Component;

import java.util.function.LongSupplier;

/** Epoch-millisecond clock that tests can replace. */
@Component
public class TimeSource {
    private volatile LongSupplier clock = System::currentTimeMillis;
    public long now() { return clock.getAsLong(); }
    public void set(LongSupplier c) { clock = c; }
}
