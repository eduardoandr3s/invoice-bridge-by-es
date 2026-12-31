package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import static es.invoicebridge.integrations.api.Provider.SUCCESS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeliveryWorkerTest {
    /** El resultado se registra antes de cerrar los demás componentes, como la conexión con la base de datos. */
    @Test
    void closingTheApplicationWaitsForTheAttemptInProgress() throws Exception {
        var queue = mock(DeliveryQueue.class);
        var gateway = mock(DeliveryGateway.class);
        var reservation = new DeliveryQueue.Reservation(1, 2, new DeliveryRequest(SUCCESS, 1, UUID.randomUUID(),
                UUID.randomUUID(), "F-1", BigDecimal.TEN));
        // No poder revisar los turnos tampoco impide atender la cola.
        doThrow(new IllegalStateException()).when(queue).createMissingTurns();
        when(queue.claim(any())).thenReturn(Optional.empty());
        when(queue.claim(SUCCESS)).thenReturn(Optional.of(reservation));
        var called = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        var result = DeliveryResult.accepted("r-1");
        when(gateway.deliver(reservation.request())).thenAnswer(call -> {
            called.countDown();
            assertThat(gate.await(10, SECONDS)).isTrue();
            return result;
        });
        var application = new GenericApplicationContext();
        application.registerBean(DeliveryWorker.class, () -> new DeliveryWorker(queue, gateway, new DeliverySettings(
                Duration.ofSeconds(30), List.of(Duration.ZERO, Duration.ZERO), 1, Duration.ofMillis(1))));
        application.refresh();
        var worker = application.getBean(DeliveryWorker.class);
        assertThat(called.await(10, SECONDS)).isTrue();
        verify(queue, timeout(10_000)).createMissingTurns();

        var closing = CompletableFuture.runAsync(application::close);
        await().atMost(Duration.ofSeconds(10)).until(() -> !worker.isRunning());
        assertThat(closing).isNotDone();
        gate.countDown();
        closing.get(10, SECONDS);
        // La cola aún tenía trabajos, pero no se ha reclamado ninguno más.
        verify(queue).record(reservation, result);
        verify(gateway).deliver(any());
    }
}
