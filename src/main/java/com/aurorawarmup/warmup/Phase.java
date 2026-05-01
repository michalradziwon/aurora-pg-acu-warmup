package com.aurorawarmup.warmup;

/** Lifecycle phase of a single warmup run. */
public enum Phase {
    PREP_PRE_COOLDOWN,
    WARMUP_RAMP,
    SEARCH_DOWN,
    DROP_BUFFER,
    COOLDOWN,
    DONE
}
