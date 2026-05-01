package com.aurorawarmup.metrics;

import com.aurorawarmup.aws.RdsClient;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ClusterStatusReaderTest {

    private Clock fixed(Instant t, AtomicReference<Instant> ref) {
        ref.set(t);
        return new Clock() {
            @Override public Instant instant() { return ref.get(); }
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId z) { return this; }
        };
    }

    @Test
    void firstReadHitsRds() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeClusterStatus("c-1")).thenReturn("available");
        AtomicReference<Instant> now = new AtomicReference<>();
        ClusterStatusReader r = new ClusterStatusReader(rds, "c-1",
                Duration.ofSeconds(3), fixed(Instant.parse("2026-04-27T12:00:00Z"), now));

        assertThat(r.read()).isEqualTo("available");
        verify(rds, times(1)).describeClusterStatus("c-1");
    }

    @Test
    void secondReadWithinTtlIsCached() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeClusterStatus("c-1")).thenReturn("available");
        AtomicReference<Instant> now = new AtomicReference<>();
        ClusterStatusReader r = new ClusterStatusReader(rds, "c-1",
                Duration.ofSeconds(3), fixed(Instant.parse("2026-04-27T12:00:00Z"), now));

        r.read();
        now.set(Instant.parse("2026-04-27T12:00:02Z"));   // +2s
        r.read();

        verify(rds, times(1)).describeClusterStatus("c-1");
    }

    @Test
    void readAfterTtlRefreshes() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeClusterStatus("c-1")).thenReturn("available", "modifying");
        AtomicReference<Instant> now = new AtomicReference<>();
        ClusterStatusReader r = new ClusterStatusReader(rds, "c-1",
                Duration.ofSeconds(3), fixed(Instant.parse("2026-04-27T12:00:00Z"), now));

        assertThat(r.read()).isEqualTo("available");
        now.set(Instant.parse("2026-04-27T12:00:04Z"));   // +4s, past TTL
        assertThat(r.read()).isEqualTo("modifying");

        verify(rds, times(2)).describeClusterStatus("c-1");
    }

    @Test
    void rdsErrorReturnsNullDoesNotThrow() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeClusterStatus("c-1"))
                .thenThrow(new RuntimeException("simulated AWS hiccup"));
        AtomicReference<Instant> now = new AtomicReference<>();
        ClusterStatusReader r = new ClusterStatusReader(rds, "c-1",
                Duration.ofSeconds(3), fixed(Instant.parse("2026-04-27T12:00:00Z"), now));

        assertThat(r.read()).isNull();
    }

    @Test
    void rdsErrorAfterSuccessReturnsCachedValue() {
        RdsClient rds = mock(RdsClient.class);
        when(rds.describeClusterStatus("c-1"))
                .thenReturn("available")
                .thenThrow(new RuntimeException("simulated AWS hiccup"));
        AtomicReference<Instant> now = new AtomicReference<>();
        ClusterStatusReader r = new ClusterStatusReader(rds, "c-1",
                Duration.ofSeconds(3), fixed(Instant.parse("2026-04-27T12:00:00Z"), now));

        assertThat(r.read()).isEqualTo("available");
        now.set(Instant.parse("2026-04-27T12:00:04Z"));   // past TTL — but RDS now errors
        // We previously had a value; rather than wipe to null, keep last known good.
        assertThat(r.read()).isEqualTo("available");
    }
}
