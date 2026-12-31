package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/** Maneja la cola desde las pruebas. El reloj está parado y solo avanza cuando la prueba lo indica. */
@TestConfiguration(proxyBeanMethods = false)
public class QueueDriver {
    private final DeliveryQueue queue;
    private final DeliveryWorker worker;
    private final ManualClock clock;

    QueueDriver(DeliveryQueue queue, DeliveryWorker worker, ManualClock clock) {
        this.queue = queue;
        this.worker = worker;
        this.clock = clock;
    }

    @Bean
    @Primary
    static ManualClock manualClock() {
        return new ManualClock();
    }

    public void start() {
        if (!worker.isRunning()) {
            worker.start();
        }
    }

    public void stop() {
        worker.stop();
    }

    public boolean isRunning() {
        return worker.isRunning();
    }

    /** Ejecuta en este hilo el siguiente intento vencido. Devuelve false si no hay ninguno. */
    public boolean run(Provider provider) {
        return worker.runNext(provider);
    }

    /** Reserva el siguiente intento y no registra ningún resultado, como si el proceso cayera durante la llamada. */
    public boolean abandon(Provider provider) {
        return queue.claim(provider).isPresent();
    }

    /** Ejecuta en este hilo todos los intentos. Adelanta el reloj la espera máxima hasta que no queda ninguno. */
    public void finish() {
        boolean executed;
        do {
            advance(Duration.ofSeconds(30));
            executed = false;
            for (var provider : Provider.values()) {
                while (run(provider)) {
                    executed = true;
                }
            }
        } while (executed);
    }

    /** Hace la revisión periódica que da turno a los trabajos aceptados por una versión sin reparto. */
    public void createMissingTurns() {
        queue.createMissingTurns();
    }

    /** La misma revisión sobre otra base, sin arrancar la aplicación. */
    public static void createMissingTurns(JdbcTemplate jdbc) {
        new DeliveryTurnRepository(jdbc).createMissing();
    }

    public void advance(Duration duration) {
        clock.now.updateAndGet(now -> now.plus(duration));
    }

    public Instant now() {
        return clock.instant();
    }

    static class ManualClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now().truncatedTo(ChronoUnit.MILLIS));

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
