package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

/** Procesa la cola con hilos propios por proveedor, para que la lentitud de uno no retrase a los demás. */
@Component
class DeliveryWorker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryQueue queue;
    private final DeliveryGateway gateway;
    private final DeliverySettings settings;
    private volatile ThreadPoolTaskScheduler threads;

    DeliveryWorker(DeliveryQueue queue, DeliveryGateway gateway, DeliverySettings settings) {
        this.queue = queue;
        this.gateway = gateway;
        this.settings = settings;
    }

    @Override
    public boolean isAutoStartup() {
        return settings.workers() > 0;
    }

    @Override
    public boolean isRunning() {
        return threads != null;
    }

    @Override
    public void start() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(settings.workers() * Provider.values().length + 1);
        scheduler.setThreadNamePrefix("delivery-");
        // Al parar, termina el intento en curso y deja el resto en la cola.
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationMillis(settings.lease().toMillis());
        scheduler.initialize();
        threads = scheduler;
        // Sin turno, un trabajo no se atiende. También al arrancar, por si la versión anterior no los guardaba.
        scheduler.scheduleWithFixedDelay(this::createMissingTurns, Duration.ofMinutes(1));
        for (var provider : Provider.values()) {
            for (int i = 0; i < settings.workers(); i++) {
                scheduler.scheduleWithFixedDelay(() -> drain(provider), settings.pollInterval());
            }
        }
    }

    @Override
    public void stop() {
        var scheduler = threads;
        threads = null;
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    private void createMissingTurns() {
        try {
            queue.createMissingTurns();
        } catch (RuntimeException ex) {
            log.error("No se pudieron revisar los turnos de la cola: {}", ex.getClass().getName());
        }
    }

    private void drain(Provider provider) {
        try {
            while (isRunning() && runNext(provider)) {
                // Continúa hasta vaciar la cola del proveedor.
            }
        } catch (RuntimeException ex) {
            // La reserva vence y el intento se repite. El mensaje puede incluir datos de la base.
            log.error("No se pudo procesar la cola de {}: {}", provider, ex.getClass().getName());
        }
    }

    /** Ejecuta un intento sin mantener una transacción abierta. Devuelve false si no hay ninguno vencido. */
    boolean runNext(Provider provider) {
        var reservation = queue.claim(provider);
        reservation.ifPresent(claimed -> queue.record(claimed, deliver(claimed.request())));
        return reservation.isPresent();
    }

    private DeliveryResult deliver(DeliveryRequest request) {
        try {
            return gateway.deliver(request);
        } catch (Throwable ex) {
            // Sin resultado, el intento se repetiría sin límite cada vez que venciera la reserva.
            log.error("Error inesperado al entregar a {}: {}", request.provider(), ex.getClass().getName());
            return DeliveryResult.noResponse();
        }
    }
}
