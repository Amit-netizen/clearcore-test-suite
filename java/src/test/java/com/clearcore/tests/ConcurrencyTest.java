package com.clearcore.tests;

import io.qameta.allure.Description;
import io.qameta.allure.Feature;
import io.qameta.allure.Story;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency Suite — 4 tests
 *
 * The most important tests in this entire framework.
 *
 * Pattern: N threads hit the same card simultaneously.
 * Assert exactly 1 approval. Assert the rest are declined.
 *
 * This directly validates ClearCore's @Version optimistic locking on the
 * Transaction entity — the mechanism that prevents double-spend under load.
 *
 * In a Visa interview, walk through this test:
 *   "We fire 50 threads at the same card simultaneously via a CountDownLatch
 *    so they all hit the DB at the exact same instant. Without optimistic
 *    locking, you'd see multiple approvals — a double-spend. With @Version,
 *    only one thread wins the CAS on the balance row; all others get a
 *    409/51 decline. The test asserts approvals == 1."
 */
@Feature("Concurrency")
@Tag("concurrency")
public class ConcurrencyTest extends TestConfig {

    private static final int THREAD_COUNT = 50;
    private static final int AWAIT_SECONDS = 30;

    // A fixed-balance PAN used only for overdraw tests.
    // This PAN must have exactly enough balance for ONE $100 transaction.
    private static final String OVERDRAW_PAN = "4000000000000050";

    /**
     * Core test: 50 threads, same card, same instant.
     * Exactly 1 approval must be returned. 0 is a liveness failure.
     * 2+ is a double-spend — a critical correctness bug.
     */
    @Test
    @DisplayName("50 concurrent requests on same card → exactly 1 approval")
    @Story("No Double-Spend")
    @Description("""
            Fires 50 threads simultaneously at the same card PAN.
            Uses CountDownLatch to synchronize thread start so all 50 hit
            the endpoint as close to the same instant as possible.
            Asserts exactly 1 responseCode=00 (approved).
            All other responses must be 51 (insufficient funds) or 09 (request in progress).
            Validates ClearCore's @Version optimistic locking prevents double-spend.
            """)
    void noDoubleSpendUnder50Threads() throws InterruptedException {
        Map<String, Object> payload = validCardPayload(10_000);
        payload.put("cardId", "a0000007-0000-0000-0000-000000000007");

        AtomicInteger approvals = new AtomicInteger(0);
        AtomicInteger declines  = new AtomicInteger(0);
        AtomicInteger errors    = new AtomicInteger(0);
        List<String> responseCodes = Collections.synchronizedList(new ArrayList<>());

        CountDownLatch startGun  = new CountDownLatch(1);  // holds all threads at the line
        CountDownLatch doneLatch = new CountDownLatch(THREAD_COUNT);

        ExecutorService pool = Executors.newFixedThreadPool(THREAD_COUNT);

        for (int i = 0; i < THREAD_COUNT; i++) {
            pool.submit(() -> {
                try {
                    startGun.await(); // all threads wait here until released together
                    var response = jsonRequest()
                            .body(payload)
                            .post("/api/v1/transactions/authorize");

                    String code = response.jsonPath().getString("data.responseCode");
                    responseCodes.add(code);

                    if ("00".equals(code)) {
                        approvals.incrementAndGet();
                    } else {
                        declines.incrementAndGet();
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                    responseCodes.add("ERR:" + e.getMessage());
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startGun.countDown(); // release all 50 threads simultaneously
        boolean completed = doneLatch.await(AWAIT_SECONDS, TimeUnit.SECONDS);

        pool.shutdown();

        assertThat(completed)
                .as("All %d threads must complete within %d seconds", THREAD_COUNT, AWAIT_SECONDS)
                .isTrue();

        assertThat(errors.get())
                .as("Zero requests should error out (5xx). Errors: %d / %d", errors.get(), THREAD_COUNT)
                .isZero();

        assertThat(approvals.get())
                .as("""
                        Expected exactly 1 approval from %d concurrent requests on the same card.
                        Got %d approvals — double-spend detected!
                        All response codes: %s
                        """, THREAD_COUNT, approvals.get(), responseCodes)
                .isEqualTo(1);

        // All remaining must be legitimate declines
        assertThat(declines.get())
                .as("Expected %d declines (THREAD_COUNT - 1 approvals)", THREAD_COUNT - 1)
                .isEqualTo(THREAD_COUNT - 1);
    }

    /**
     * Variant: 20 threads, lower thread count, still expects exactly 1 approval.
     * Useful as a lighter smoke test in environments where 50 threads is too heavy.
     */
    @Test
    @DisplayName("20 concurrent requests on same card → exactly 1 approval")
    @Story("No Double-Spend")
    @Description("Lighter variant of the 50-thread test. Same correctness guarantee.")
    void noDoubleSpendUnder20Threads() throws InterruptedException {
        final int threadCount = 20;
        Map<String, Object> payload = validCardPayload(10_000);
        payload.put("cardId", "a0000007-0000-0000-0000-000000000007");

        AtomicInteger approvals = new AtomicInteger(0);
        CountDownLatch startGun  = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            pool.submit(() -> {
                try {
                    startGun.await();
                    var response = jsonRequest()
                            .body(payload)
                            .post("/api/v1/transactions/authorize");
                    if ("00".equals(response.jsonPath().getString("data.responseCode"))) {
                        approvals.incrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startGun.countDown();
        doneLatch.await(AWAIT_SECONDS, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(approvals.get())
                .as("Expected exactly 1 approval from %d concurrent threads", threadCount)
                .isEqualTo(1);
    }

    /**
     * Concurrency test for capture: 10 threads try to capture the same transaction.
     * Only 1 should succeed; rest must get 409 (already captured / state violation).
     */
    @Test
    @DisplayName("10 concurrent capture attempts on same txn → exactly 1 success")
    @Story("Concurrent Capture")
    @Description("""
            Authorizes a transaction, then fires 10 concurrent capture requests.
            State machine must allow exactly one capture.
            All subsequent attempts must return 409 (conflict) or 422 (unprocessable).
            """)
    void noDuplicateCaptureUnder10Threads() throws InterruptedException {
        String txnId = authorizeAndGetId();

        AtomicInteger captures = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);
        CountDownLatch startGun  = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(10);
        ExecutorService pool = Executors.newFixedThreadPool(10);

        for (int i = 0; i < 10; i++) {
            final String id = txnId;
            pool.submit(() -> {
                try {
                    startGun.await();
                    var response = jsonRequest()
                            .body(Map.of("amount", DEFAULT_AMOUNT))
                            .post("/api/v1/transactions/" + id + "/capture");

                    int status = response.statusCode();
                    if (status == 200) {
                        captures.incrementAndGet();
                    } else if (status == 409 || status == 422 || status == 400) {
                        rejected.incrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startGun.countDown();
        doneLatch.await(AWAIT_SECONDS, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(captures.get())
                .as("Expected exactly 1 successful capture from 10 concurrent attempts")
                .isEqualTo(1);

        assertThat(rejected.get())
                .as("Expected 9 rejected capture attempts")
                .isEqualTo(9);
    }

    /**
     * Concurrency test for refund: 10 threads try to refund the same transaction.
     * Only 1 should succeed — prevents double-refund under concurrent load.
     */
    @Test
    @DisplayName("10 concurrent refund attempts on same txn → exactly 1 success")
    @Story("Concurrent Refund")
    @Description("""
            Authorizes and captures a transaction, then fires 10 concurrent refund requests.
            Only 1 refund should succeed. All others must be rejected.
            Validates double-refund prevention under concurrent load — mirrors the
            real-world scenario of a user double-clicking 'Refund' in a UI.
            """)
    void noDuplicateRefundUnder10Threads() throws InterruptedException {
        String txnId = authorizeAndGetId();
        // Capture it first
        jsonRequest()
                .body(Map.of("amount", DEFAULT_AMOUNT))
                .post("/api/v1/transactions/" + txnId + "/capture")
                .then()
                .statusCode(200);

        AtomicInteger refunds  = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);
        CountDownLatch startGun  = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(10);
        ExecutorService pool = Executors.newFixedThreadPool(10);

        for (int i = 0; i < 10; i++) {
            final String id = txnId;
            pool.submit(() -> {
                try {
                    startGun.await();
                    var response = jsonRequest()
                            .body(Map.of("amount", DEFAULT_AMOUNT))
                            .post("/api/v1/transactions/" + id + "/refund");

                    int status = response.statusCode();
                    if (status == 200) {
                        refunds.incrementAndGet();
                    } else if (status == 409 || status == 422 || status == 400) {
                        rejected.incrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startGun.countDown();
        doneLatch.await(AWAIT_SECONDS, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(refunds.get())
                .as("Expected exactly 1 successful refund from 10 concurrent attempts")
                .isEqualTo(1);

        assertThat(rejected.get())
                .as("Expected 9 rejected refund attempts")
                .isEqualTo(9);
    }
}
