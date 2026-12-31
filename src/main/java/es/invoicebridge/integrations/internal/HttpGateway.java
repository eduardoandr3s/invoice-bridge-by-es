package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import javax.net.ssl.SSLHandshakeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "bridge.delivery.mode", havingValue = "http")
@EnableConfigurationProperties(HttpProviders.class)
class HttpGateway implements DeliveryGateway {
    private static final Logger log = LoggerFactory.getLogger(HttpGateway.class);
    private static final Pattern RECEIPT = Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private final HttpProviders settings;
    private final ObjectMapper mapper;
    private final HttpClient client;

    HttpGateway(HttpProviders settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
        client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(settings.connectTimeout())
                .build();
        if (settings.allowPlaintext()) {
            log.warn("allow-plaintext activo. Las entregas pueden viajar sin cifrar.");
        }
    }

    private record Document(UUID invoiceId, String number, BigDecimal amount, String currency) {}

    @Override
    public String mode() {
        return "HTTP";
    }

    @Override
    public Duration timeout() {
        return settings.connectTimeout().plus(settings.responseTimeout());
    }

    @Override
    public DeliveryResult deliver(DeliveryRequest delivery) {
        var destination = settings.providers().get(delivery.provider());
        var request = HttpRequest.newBuilder(destination.uri())
                .header("Authorization", "Bearer " + destination.token())
                .header("Idempotency-Key", delivery.key().toString())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "InvoiceBridge")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(new Document(
                        delivery.invoiceReference(), delivery.number(), delivery.amount(), "EUR"))))
                .build();
        int limit = (int) settings.maxResponseSize().toBytes();
        var exchange = client.sendAsync(request, info -> new LimitedBody(isAccepted(info.statusCode()) ? limit : 0));
        try {
            // El timeout de HttpRequest termina con las cabeceras. Este plazo incluye también el cuerpo.
            var response = exchange.get(timeout().toMillis(), TimeUnit.MILLISECONDS);
            return report(delivery, "HTTP " + response.statusCode(), classify(response));
        } catch (TimeoutException ex) {
            exchange.cancel(true);
            return report(delivery, "plazo agotado", DeliveryResult.noResponse());
        } catch (InterruptedException ex) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            return report(delivery, "interrumpido", DeliveryResult.unreadable());
        } catch (ExecutionException ex) {
            var cause = ex.getCause();
            // Sin conexión establecida, el proveedor no ha podido recibir la entrega.
            boolean unsent = cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException
                    || cause instanceof SSLHandshakeException;
            return report(delivery, cause.getClass().getSimpleName(),
                    unsent ? DeliveryResult.unavailable() : DeliveryResult.noResponse());
        }
    }

    private static boolean isAccepted(int status) {
        return status == 200 || status == 201;
    }

    private DeliveryResult classify(HttpResponse<Optional<byte[]>> response) {
        int status = response.statusCode();
        if (isAccepted(status)) {
            return response.body().flatMap(this::receipt)
                    .map(DeliveryResult::accepted).orElseGet(DeliveryResult::unreadable);
        }
        return switch (status) {
            case 408, 429, 503 -> DeliveryResult.unavailable();
            // El proveedor ya guarda un recibo para esta clave con otro contenido.
            case 409 -> DeliveryResult.unreadable();
            default -> switch (status / 100) {
                case 2 -> DeliveryResult.unreadable();
                case 5 -> DeliveryResult.noResponse();
                default -> DeliveryResult.rejected();
            };
        };
    }

    private Optional<String> receipt(byte[] body) {
        try {
            var receipt = mapper.readTree(body).path("receiptId");
            return receipt.isString() && RECEIPT.matcher(receipt.asString()).matches()
                    ? Optional.of(receipt.asString()) : Optional.empty();
        } catch (JacksonException ex) {
            return Optional.empty();
        }
    }

    private static DeliveryResult report(DeliveryRequest delivery, String cause, DeliveryResult result) {
        log.info("Entrega a {}, intento {}: {} ({})", delivery.provider(), delivery.attempt(), result.status(), cause);
        return result;
    }
}
