package com.clearcore.tests;

import io.qameta.allure.Description;
import io.qameta.allure.Feature;
import io.qameta.allure.Story;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Latency SLA Suite — 5 tests
 *
 * Asserts that ClearCore's authorization endpoint meets production SLAs:
 *   - p95 < 200 ms
 *   - p99 < 500 ms
 *   - p50 (median) < 100 ms
 *
 * Runs 1,000 sequential requests to build a latency distribution.
 * Fails CI if any SLA is breached — this is a hard gate, not advisory.
 *
 * Why sequential (not parallel)? We're measuring single-request latency,
 * not throughput. Parallel would introduce thread-scheduling noise.
 * The concurrency test (ConcurrencyTest.java) handles multi-thread load.
 */
@Feature("Latency SLA")
@Tag("latency")
public class LatencySlaTest extends TestConfig {

    private static final int SAMPLE_SIZE = 1000;
    private static final long P95_SLA_MS = 200;
    private static final long P99_SLA_MS = 500;
    private static final long P50_SLA_MS = 100;

    // Capture latencies lazily — computed once, reused across all test methods
    private static long[] latencies = null;
    private static final Object latch = new Object();

    /**
     * Warm up the JVM + connection pool, then collect SAMPLE_SIZE latencies.
     * Called lazily on first test — results cached for subsequent tests.
     */
    private static long[] collectLatencies() {
        synchronized (latch) {
            if (latencies != null) return latencies;

            // 50-request warmup (not measured)
            Map<String, Object> warmupPayload = validCardPayload();
            for (int i = 0; i < 50; i++) {
                jsonRequest()
                        .body(warmupPayload)
                        .post("/api/v1/authorize");
            }

            // Measured run
            long[] times = new long[SAMPLE_SIZE];
            for (int i = 0; i < SAMPLE_SIZE; i++) {
                Map<String, Object> payload = validCardPayload();

                long start = System.currentTimeMillis();
                jsonRequest()
                        .body(payload)
                        .post("/api/v1/authorize")
                        .then()
                        .statusCode(201);
                times[i] = System.currentTimeMillis() - start;
            }

            Arrays.sort(times);
            latencies = times;
            return times;
        }
    }

    @Test
    @DisplayName("Auth endpoint p95 < 200 ms")
    @Story("p95 SLA")
    @Description("Over 1000 sequential requests, the 950th percentile latency must be under 200ms")
    void authP95Under200ms() {
        long[] times = collectLatencies();
        long p95 = times[(int) (SAMPLE_SIZE * 0.95)];

        assertThat(p95)
                .as("p95 latency (ms) — SLA: < %d ms, actual: %d ms", P95_SLA_MS, p95)
                .isLessThan(P95_SLA_MS);
    }

    @Test
    @DisplayName("Auth endpoint p99 < 500 ms")
    @Story("p99 SLA")
    @Description("Over 1000 sequential requests, the 990th percentile latency must be under 500ms")
    void authP99Under500ms() {
        long[] times = collectLatencies();
        long p99 = times[(int) (SAMPLE_SIZE * 0.99)];

        assertThat(p99)
                .as("p99 latency (ms) — SLA: < %d ms, actual: %d ms", P99_SLA_MS, p99)
                .isLessThan(P99_SLA_MS);
    }

    @Test
    @DisplayName("Auth endpoint p50 (median) < 100 ms")
    @Story("p50 SLA")
    @Description("Median latency over 1000 requests must be under 100ms")
    void authMedianUnder100ms() {
        long[] times = collectLatencies();
        long p50 = times[SAMPLE_SIZE / 2];

        assertThat(p50)
                .as("p50 latency (ms) — SLA: < %d ms, actual: %d ms", P50_SLA_MS, p50)
                .isLessThan(P50_SLA_MS);
    }

    @Test
    @DisplayName("Zero requests exceed 1000 ms (no outlier spikes)")
    @Story("Outlier Spike")
    @Description("No individual request should take longer than 1 second — outlier spikes indicate GC pause or cold start")
    void noRequestExceeds1000ms() {
        long[] times = collectLatencies();
        long max = times[SAMPLE_SIZE - 1];

        assertThat(max)
                .as("Max latency (ms): %d — no request should exceed 1000ms", max)
                .isLessThan(1000);
    }

    @Test
    @DisplayName("Latency distribution summary logged to Allure")
    @Story("Distribution")
    @Description("Attach latency percentiles to the Allure report for visibility")
    void latencyDistributionReport() {
        long[] times = collectLatencies();

        long p50  = times[SAMPLE_SIZE / 2];
        long p75  = times[(int) (SAMPLE_SIZE * 0.75)];
        long p90  = times[(int) (SAMPLE_SIZE * 0.90)];
        long p95  = times[(int) (SAMPLE_SIZE * 0.95)];
        long p99  = times[(int) (SAMPLE_SIZE * 0.99)];
        long p999 = times[(int) (SAMPLE_SIZE * 0.999)];
        long max  = times[SAMPLE_SIZE - 1];
        double avg = Arrays.stream(times).average().orElse(0);

        String report = String.format(
                """
                Latency Distribution (%d samples)
                ─────────────────────────────────
                  p50  : %4d ms
                  p75  : %4d ms
                  p90  : %4d ms
                  p95  : %4d ms  ← SLA: < %d ms
                  p99  : %4d ms  ← SLA: < %d ms
                  p99.9: %4d ms
                  max  : %4d ms
                  avg  : %5.1f ms
                """,
                SAMPLE_SIZE, p50, p75, p90, p95, P95_SLA_MS,
                p99, P99_SLA_MS, p999, max, avg
        );

        System.out.println(report);
        io.qameta.allure.Allure.addAttachment("Latency Distribution", report);

        // This test always passes — it's a reporting test
        assertThat(times).hasSize(SAMPLE_SIZE);
    }
}
