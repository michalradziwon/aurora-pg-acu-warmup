package com.aurorawarmup.prep;

import com.aurorawarmup.aws.RdsClient;
import com.aurorawarmup.aws.RdsEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FailoverMonitorTest {

    @Test
    void detectionPathNonPollingVersion() {
        RdsClient rds = mock(RdsClient.class);
        Queue<List<RdsEvent>> responses = new ConcurrentLinkedQueue<>(List.of(
                List.of(),
                List.of(new RdsEvent(Instant.now(), "failover", "completed")) ));
        when(rds.describeRecentEvents(any(), any(), any())).thenAnswer(i -> {
            List<RdsEvent> v = responses.poll();
            return v == null ? List.<RdsEvent>of() : v;
        });

        AtomicBoolean callbackFired = new AtomicBoolean();
        FailoverMonitor monitor = new FailoverMonitor(rds, "c-1", () -> callbackFired.set(true));
        try {
            var m = FailoverMonitor.class.getDeclaredMethod("pollSafe");
            m.setAccessible(true);
            m.invoke(monitor);
            assertThat(monitor.isFailoverDetected()).isFalse();
            m.invoke(monitor);
            assertThat(monitor.isFailoverDetected()).isTrue();
            assertThat(callbackFired.get()).isTrue();
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
