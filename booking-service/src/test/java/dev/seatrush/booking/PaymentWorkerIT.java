package dev.seatrush.booking;

import static dev.seatrush.booking.OrderStatus.AUTHORIZING;
import static dev.seatrush.booking.OrderStatus.CANCELLED;
import static dev.seatrush.booking.OrderStatus.CANCELLING;
import static dev.seatrush.booking.OrderStatus.CAPTURE_FAILED;
import static dev.seatrush.booking.OrderStatus.CAPTURING;
import static dev.seatrush.booking.OrderStatus.CONFIRMED;
import static dev.seatrush.booking.OrderStatus.CONFIRMING;
import static dev.seatrush.booking.OrderStatus.DECLINED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import dev.seatrush.common.events.SeatHeld;

/** Real MySQL, fake payment-service. Automatic runs are off (1h interval); tests call runOnce() themselves. */
@SpringBootTest(properties = {"seatrush.worker.poll-ms=3600000", "seatrush.outbox.poll-ms=3600000"})
@Import(TestcontainersConfig.class)
class PaymentWorkerIT {

    private static final RuntimeException NO_REPLY = new ResourceAccessException("timeout");
    private static final RuntimeException CONFLICT = HttpClientErrorException.create(
            HttpStatus.CONFLICT, "Conflict", HttpHeaders.EMPTY, new byte[0], null);

    @Autowired PaymentWorker worker;
    @Autowired OrderStore store;
    @Autowired OrderRepository orders;
    @Autowired JdbcTemplate jdbc;
    @Autowired HikariDataSource pool;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired TaskScheduler scheduler;
    @MockitoBean PaymentClient payments;
    private final String orderRef = UUID.randomUUID().toString();

    @BeforeEach
    void emptyTables() {
        jdbc.update("DELETE FROM booking_order"); // runOnce() takes every due order, so none may be left over
        jdbc.update("DELETE FROM outbox");
    }

    private void createOrder(String orderRef, Duration holdLeft) {
        Instant now = Instant.now();
        store.create(new SeatHeld("event-1", "seat-1", orderRef, "alice", now, now.plus(holdLeft)));
    }

    /** One due order in the given state. */
    private void orderIn(OrderStatus status) {
        createOrder(orderRef, Duration.ofMinutes(5));
        if (status != AUTHORIZING) assertThat(store.move(orderRef, AUTHORIZING, status)).isTrue();
    }

    private void makeDue() {
        jdbc.update("UPDATE booking_order SET next_attempt_at = NOW(3) - INTERVAL 1 SECOND");
    }

    private OrderStatus status() {
        return orders.findById(orderRef).orElseThrow().getStatus();
    }

    private List<String> commands() {
        return jdbc.queryForList("SELECT event_type FROM outbox ORDER BY id", String.class);
    }

    private long secondsUntilNextAttempt() {
        return Math.round(jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(MICROSECOND, NOW(3), next_attempt_at) / 1000000 FROM booking_order", Double.class));
    }

    // --- one test per line of the plan's table ---

    @Test
    void authorizedAsksInventoryToSell() {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenReturn(PaymentStatus.AUTHORIZED);
        worker.runOnce();
        assertThat(status()).isEqualTo(CONFIRMING);
        assertThat(commands()).containsExactly("ConfirmSeat");
    }

    @Test
    void declinedFreesSeat() {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenReturn(PaymentStatus.DECLINED);
        worker.runOnce();
        assertThat(status()).isEqualTo(DECLINED);
        assertThat(commands()).containsExactly("ReleaseSeat");
    }

    @Test
    void refusedAuthorizationIsCancelled() {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenThrow(CONFLICT);
        worker.runOnce();
        assertThat(status()).isEqualTo(CANCELLING);
    }

    @Test
    void pastDeadlineNeverAuthorizes() {
        createOrder(orderRef, Duration.ofSeconds(-1));
        worker.runOnce();
        assertThat(status()).isEqualTo(CANCELLING);
        verifyNoInteractions(payments);
    }

    @Test
    void capturedConfirmsOrder() {
        orderIn(CAPTURING);
        when(payments.capture(orderRef)).thenReturn(PaymentStatus.CAPTURED);
        worker.runOnce();
        assertThat(status()).isEqualTo(CONFIRMED);
    }

    @Test
    void refusedCaptureIsParked() {
        orderIn(CAPTURING);
        when(payments.capture(orderRef)).thenThrow(CONFLICT);
        worker.runOnce();
        assertThat(status()).isEqualTo(CAPTURE_FAILED);
        assertThat(commands()).as("the seat stays sold").isEmpty();
    }

    @Test
    void captureIsParkedAfterTenthFailure() {
        orderIn(CAPTURING);
        when(payments.capture(orderRef)).thenThrow(NO_REPLY);
        for (int i = 1; i <= 9; i++) {
            worker.runOnce();
            makeDue();
        }
        assertThat(status()).isEqualTo(CAPTURING);

        worker.runOnce();

        assertThat(status()).isEqualTo(CAPTURE_FAILED);
        verify(payments, times(10)).capture(orderRef);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"CANCELLED", "DECLINED"})
    void cancelledPaymentEndsOrder(PaymentStatus reply) {
        orderIn(CANCELLING);
        when(payments.cancel(orderRef)).thenReturn(reply);
        worker.runOnce();
        assertThat(status()).isEqualTo(CANCELLED);
    }

    @Test
    void cancelIsNeverGivenUp() {
        orderIn(CANCELLING);
        jdbc.update("UPDATE booking_order SET attempts = 500");
        when(payments.cancel(orderRef)).thenThrow(NO_REPLY);
        worker.runOnce();
        assertThat(status()).isEqualTo(CANCELLING);
        assertThat(secondsUntilNextAttempt()).isBetween(28L, 30L); // the longest wait
    }

    // --- failures and timing ---

    @Test
    void lostReplyIsRetried() {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenThrow(NO_REPLY).thenReturn(PaymentStatus.AUTHORIZED);

        worker.runOnce();
        assertThat(status()).isEqualTo(AUTHORIZING);
        assertThat(secondsUntilNextAttempt()).isBetween(0L, 1L);

        makeDue();
        worker.runOnce();
        assertThat(status()).isEqualTo(CONFIRMING);
        assertThat(commands()).containsExactly("ConfirmSeat");
    }

    /** The lost reply may have reserved the money, so the payment must be cancelled, not just forgotten. */
    @Test
    void deadlineDuringRetriesNeverAuthorizesAgain() {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenThrow(NO_REPLY);
        when(payments.cancel(orderRef)).thenReturn(PaymentStatus.CANCELLED);
        worker.runOnce();

        jdbc.update("UPDATE booking_order SET hold_expires_at = NOW(3) - INTERVAL 1 SECOND");
        makeDue();
        worker.runOnce(); // notices the deadline
        worker.runOnce(); // cancels

        verify(payments, times(1)).authorize(orderRef);
        verify(payments, times(1)).cancel(orderRef);
        assertThat(status()).isEqualTo(CANCELLED);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"CONFIRMING", "CONFIRMED", "DECLINED", "CANCELLED", "CAPTURE_FAILED"})
    void otherStatesAreLeftAlone(OrderStatus state) {
        orderIn(state);
        worker.runOnce();
        assertThat(status()).isEqualTo(state);
        verifyNoInteractions(payments);
    }

    @Test
    void claimedOrderIsNotTakenTwice() {
        orderIn(AUTHORIZING);
        assertThat(store.claimDue(10)).hasSize(1);
        assertThat(store.claimDue(10)).isEmpty();
        assertThat(secondsUntilNextAttempt()).isBetween(8L, 10L);
    }

    @Test
    void expiredLeaseIsPickedUp() {
        orderIn(AUTHORIZING);
        store.claimDue(10); // this worker "crashes"
        makeDue();
        assertThat(store.claimDue(10)).extracting(BookingOrder::getOrderRef).containsExactly(orderRef);
    }

    @Test
    void oneBrokenOrderDoesNotStopTheOthers() {
        orderIn(AUTHORIZING);
        String broken = UUID.randomUUID().toString();
        createOrder(broken, Duration.ofMinutes(5));
        when(payments.authorize(broken)).thenThrow(new IllegalStateException("bug"));
        when(payments.authorize(orderRef)).thenReturn(PaymentStatus.AUTHORIZED);
        worker.runOnce();
        assertThat(status()).isEqualTo(CONFIRMING);
        assertThat(orders.findById(broken).orElseThrow().getStatus()).isEqualTo(AUTHORIZING);
    }

    /** Regression test for bug 023: anything handle() doesn't catch must still show up in the log. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void errorThatEscapesTheHandlerIsPrinted(CapturedOutput output) throws InterruptedException {
        orderIn(AUTHORIZING);
        when(payments.authorize(orderRef)).thenThrow(new StackOverflowError("simulated escape"));
        worker.runOnce();
        // Java prints it just after runOnce() returns, so give it a moment.
        for (int i = 0; i < 50 && !output.getAll().contains("simulated escape"); i++) Thread.sleep(100);
        assertThat(output).contains("simulated escape");
    }

    @Test
    void slowPaymentsRunInParallel() {
        for (int i = 0; i < 20; i++) createOrder(UUID.randomUUID().toString(), Duration.ofMinutes(5));
        when(payments.authorize(anyString())).thenAnswer(call -> {
            Thread.sleep(500);
            return PaymentStatus.AUTHORIZED;
        });

        long start = System.nanoTime();
        worker.runOnce();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5)); // one by one: 10s
        assertThat(commands()).hasSize(20);
        verify(payments, never()).cancel(anyString());
    }

    @Test
    void noDatabaseConnectionIsHeldDuringPaymentCall() {
        orderIn(AUTHORIZING);
        var inUse = new AtomicInteger(-1);
        when(payments.authorize(orderRef)).thenAnswer(call -> {
            inUse.set(pool.getHikariPoolMXBean().getActiveConnections());
            return PaymentStatus.AUTHORIZED;
        });
        worker.runOnce();
        assertThat(inUse).hasValue(0);
    }

    /** The first worker's transaction is still open, so its rows are locked. It must not lock more than it took (bug 017). */
    @Test
    void secondWorkerTakesTheRemainingOrders() {
        for (int i = 0; i < 60; i++) {
            String ref = UUID.randomUUID().toString();
            createOrder(ref, Duration.ofMinutes(5));
            if (i % 2 == 0) store.move(ref, AUTHORIZING, CAPTURING);
        }
        makeDue();
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

        transaction.executeWithoutResult(status -> {
            assertThat(store.claimDue(40)).hasSize(40);
            assertThat(CompletableFuture.supplyAsync(() -> store.claimDue(40)).orTimeout(10, TimeUnit.SECONDS).join())
                    .hasSize(20);
        });
    }

    /** The payment worker and the outbox relay are both scheduled jobs; a slow payment must not stop the relay (bug 018). */
    @Test
    void oneSlowScheduledJobDoesNotBlockAnother() throws Exception {
        var slowStarted = new CountDownLatch(1);
        var otherRan = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var slow = scheduler.scheduleWithFixedDelay(() -> {
            slowStarted.countDown();
            try {
                finish.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, Duration.ofHours(1));
        assertThat(slowStarted.await(5, TimeUnit.SECONDS)).isTrue();
        var other = scheduler.scheduleWithFixedDelay(otherRan::countDown, Duration.ofHours(1));
        try {
            assertThat(otherRan.await(5, TimeUnit.SECONDS)).as("second job ran while the first was busy").isTrue();
        } finally {
            finish.countDown();
            slow.cancel(true);
            other.cancel(true);
        }
    }

    /** 60 orders, batch size 50: the rest must not wait for the next poll (bug 019). */
    @Test
    void runAllRepeatsWhileBatchesAreFull() {
        for (int i = 0; i < 60; i++) createOrder(UUID.randomUUID().toString(), Duration.ofMinutes(5));
        makeDue();
        when(payments.authorize(anyString())).thenReturn(PaymentStatus.AUTHORIZED);
        worker.runAll();
        assertThat(commands()).hasSize(60);
    }
}
