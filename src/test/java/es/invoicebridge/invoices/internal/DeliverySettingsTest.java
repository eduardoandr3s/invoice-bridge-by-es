package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Configuración de la cola a partir de application.properties, con un plazo de cuatro segundos por intento. */
class DeliverySettingsTest {
    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Queue.class);

    @Import({DeliveryQueue.class, DeliveryWorker.class})
    static class Queue {
        @Bean
        DeliveryGateway gateway() {
            var gateway = mock(DeliveryGateway.class);
            when(gateway.timeout()).thenReturn(Duration.ofSeconds(4));
            return gateway;
        }

        @Bean
        CompanyAccess access() {
            return mock(CompanyAccess.class);
        }

        @Bean
        InvoiceRepository invoices() {
            return mock(InvoiceRepository.class);
        }

        @Bean
        DeliveryRepository deliveries() {
            return mock(DeliveryRepository.class);
        }

        @Bean
        DeliveryTurnRepository turns() {
            return mock(DeliveryTurnRepository.class);
        }

        @Bean
        OperationLog operations() {
            return mock(OperationLog.class);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    @Test
    void usesThePublishedDefaultsAndStartsTheWorkers() {
        application.run(context -> {
            assertThat(context.getBean(DeliverySettings.class)).isEqualTo(new DeliverySettings(Duration.ofSeconds(30),
                    List.of(Duration.ofSeconds(5), Duration.ofSeconds(30)), 2, Duration.ofSeconds(1)));
            assertThat(context.getBean(DeliveryWorker.class).isRunning()).isTrue();
        });
    }

    @Test
    void startsWithoutWorkers() {
        application.withPropertyValues("bridge.delivery.workers=0")
                .run(context -> assertThat(context.getBean(DeliveryWorker.class).isRunning()).isFalse());
    }

    @ParameterizedTest
    @ValueSource(strings = {"lease=4001ms", "retry-delays=0s,0s", "workers=32", "poll-interval=1ms"})
    void acceptsLimitValues(String property) {
        application.withPropertyValues("bridge.delivery." + property)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"lease=4s", "lease=3999ms", "lease=0s", "lease=-30s", "lease=", "lease=pronto",
            "retry-delays=", "retry-delays=5s", "retry-delays=5s,30s,60s", "retry-delays=-1ms,30s", "retry-delays=5s,-1ms",
            "retry-delays=5s,luego", "workers=-1", "workers=33", "workers=", "workers=dos",
            "poll-interval=0s", "poll-interval=-1s", "poll-interval="})
    void refusesToStartWithInvalidValues(String property) {
        application.withPropertyValues("bridge.delivery." + property)
                .run(context -> assertThat(context).hasFailed());
    }
}
