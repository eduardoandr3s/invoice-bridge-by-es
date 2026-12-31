package es.invoicebridge.integrations.internal;

import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class HttpGatewayTest {
    private static final Duration CONNECT = Duration.ofMillis(300);
    private static final Duration RESPONSE = Duration.ofMillis(300);
    private static final Duration LONG = Duration.ofSeconds(20);
    private static final int LIMIT = 1024;
    private static final String RECEIPT = "{\"receiptId\":\"r-1\"}";

    private final DeliveryRequest delivery = new DeliveryRequest(Provider.SUCCESS, 1, UUID.randomUUID(),
            UUID.randomUUID(), "F-ñ1", new BigDecimal("42.70"));
    private Endpoint endpoint;

    @BeforeEach
    void start() throws IOException {
        endpoint = new Endpoint();
    }

    @AfterEach
    void stop() throws IOException {
        endpoint.close();
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201})
    void acceptsReceiptsAndSendsOnlyTheAgreedDocument(int status) {
        endpoint.reply = socket -> write(socket, response(status, "", RECEIPT));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.accepted("r-1"));

        assertThat(endpoint.requests).hasSize(1);
        var request = endpoint.requests.getFirst();
        assertThat(request.line()).isEqualTo("POST /deliveries HTTP/1.1");
        assertThat(request.headers()).containsEntry("authorization", "Bearer token-SUCCESS")
                .containsEntry("idempotency-key", delivery.key().toString())
                .containsEntry("content-type", "application/json").containsEntry("user-agent", "InvoiceBridge")
                .containsOnlyKeys("authorization", "idempotency-key", "content-type", "accept", "content-length",
                        "host", "user-agent");
        assertThat(request.body()).isEqualTo("""
                {"invoiceId":"%s","number":"F-ñ1","amount":42.70,"currency":"EUR"}"""
                .formatted(delivery.invoiceReference()));
    }

    @ParameterizedTest
    @CsvSource({
            "408, FAILED, true", "429, FAILED, true", "503, FAILED, true",
            "500, UNCERTAIN, true", "502, UNCERTAIN, true", "504, UNCERTAIN, true",
            "202, UNCERTAIN, false", "204, UNCERTAIN, false", "206, UNCERTAIN, false",
            "400, FAILED, false", "401, FAILED, false", "404, FAILED, false", "407, FAILED, false",
            "409, UNCERTAIN, false", "422, FAILED, false", "304, FAILED, false"})
    void classifiesEachStatusWithOneCallAndIgnoresItsReceipt(int status, DeliveryResult.Status expected, boolean retryable) {
        // Solo 200 y 201 permiten leer un recibo. Retry-After no provoca otra llamada.
        endpoint.reply = socket -> write(socket, response(status, "Retry-After: 0\r\n",
                status == 204 || status == 304 ? "" : RECEIPT));
        assertThat(deliver(LONG)).isEqualTo(new DeliveryResult(expected, retryable, null));
        assertThat(endpoint.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void rejectsRedirectsWithoutFollowingThem(int status) {
        endpoint.reply = socket -> write(socket, response(status, "Location: " + endpoint.url("/other") + "\r\n", ""));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.rejected());
        assertThat(endpoint.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "[]", "\"r-1\"", "{\"receiptId\":null}", "{\"receiptId\":7}",
            "{\"receiptId\":\"\"}", "{\"receiptId\":\"a b\"}", "{\"receiptId\":\"a\\n\"}", "{\"receiptId\":[\"r-1\"]}",
            "{\"receipt\":\"r-1\"}", "{\"receiptId\":\"r-1\"", "<html/>", RECEIPT + "x"})
    void keepsAnAcceptanceWithoutAValidReceiptUncertain(String body) {
        endpoint.reply = socket -> write(socket, response(200, "", body));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unreadable());
        assertThat(endpoint.requests).hasSize(1);
    }

    @Test
    void limitsReceiptLength() {
        endpoint.reply = socket -> write(socket, response(200, "", "{\"receiptId\":\"" + "r".repeat(100) + "\"}"));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.accepted("r".repeat(100)));
        endpoint.reply = socket -> write(socket, response(200, "", "{\"receiptId\":\"" + "r".repeat(101) + "\"}"));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unreadable());
    }

    @Test
    void readsUpToTheSizeLimit() {
        String padding = " ".repeat(LIMIT - RECEIPT.length());
        endpoint.reply = socket -> write(socket, response(200, "", RECEIPT + padding));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.accepted("r-1"));
        endpoint.reply = socket -> write(socket, response(200, "", RECEIPT + padding + " "));
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unreadable());
    }

    @Test
    void stopsReadingAnEndlessBody() throws Exception {
        endpoint.reply = socket -> {
            write(socket, "HTTP/1.1 200 OK\r\n\r\n" + RECEIPT);
            drip(socket, " ".repeat(LIMIT), 0);
        };
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unreadable());
        assertThat(endpoint.disconnected.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void discardsTheBodyOfAFailureWithoutWaitingForIt() throws Exception {
        endpoint.reply = socket -> {
            write(socket, "HTTP/1.1 503 X\r\nContent-Length: 1000000\r\n\r\n");
            drip(socket, "x", 20);
        };
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unavailable());
        assertThat(endpoint.disconnected.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void timesOutWhenHeadersNeverArrive() throws Exception {
        endpoint.reply = HttpGatewayTest::awaitDisconnection;
        assertTimesOut();
    }

    @Test
    void timesOutWhenTheBodyTricklesBeyondTheDeadline() throws Exception {
        endpoint.reply = socket -> {
            write(socket, "HTTP/1.1 200 OK\r\nContent-Length: " + LIMIT + "\r\n\r\n");
            drip(socket, " ", 20);
        };
        assertTimesOut();
    }

    private void assertTimesOut() throws InterruptedException {
        long start = System.nanoTime();
        assertThat(deliver(RESPONSE)).isEqualTo(DeliveryResult.noResponse());
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(RESPONSE, CONNECT.plus(RESPONSE).plusSeconds(3));
        assertThat(endpoint.disconnected.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(endpoint.requests).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "HTTP/1.1 200", "HTTP/1.1 200 OK\r\nContent-Length: 19\r\n\r\n{\"receiptId\"", "basura\r\n\r\n"})
    void keepsADroppedConnectionUncertainWithoutRepeatingTheCall(String partial) {
        endpoint.reply = socket -> write(socket, partial);
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.noResponse());
        assertThat(endpoint.requests).hasSize(1);
    }

    @Test
    void doesNotRepeatTheCallWhenAReusedConnectionIsDropped() {
        var gateway = gateway(endpoint.url("/deliveries"), LONG);
        endpoint.keepAlive = true;
        endpoint.reply = socket -> write(socket, response(200, "", RECEIPT));
        assertThat(gateway.deliver(delivery)).isEqualTo(DeliveryResult.accepted("r-1"));
        endpoint.reply = Socket::close;
        assertThat(gateway.deliver(delivery)).isEqualTo(DeliveryResult.noResponse());
        assertThat(endpoint.requests).hasSize(2);
    }

    @Test
    void knowsThatARefusedConnectionDeliveredNothing() throws IOException {
        endpoint.close();
        assertThat(deliver(LONG)).isEqualTo(DeliveryResult.unavailable());
    }

    @Test
    void knowsThatAnUnresolvedHostDeliveredNothing() {
        // Docker retira el nombre del servicio al detenerlo.
        assertThat(gateway("http://proveedor.invalid/deliveries", LONG).deliver(delivery))
                .isEqualTo(DeliveryResult.unavailable());
    }

    @Test
    void knowsThatAConnectionTimeoutDeliveredNothing() throws IOException {
        // El plazo de conexión incluye el saludo TLS, que este servidor nunca contesta.
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            assertThat(gateway("https://127.0.0.1:" + silent.getLocalPort() + "/deliveries", LONG).deliver(delivery))
                    .isEqualTo(DeliveryResult.unavailable());
        }
    }

    @Test
    void knowsThatAFailedTlsHandshakeDeliveredNothing() throws IOException {
        try (var plain = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> {
                while (!plain.isClosed()) {
                    try (var socket = plain.accept()) {
                        socket.getInputStream().read(new byte[8 * LIMIT]);
                    } catch (IOException ignored) {
                        // El cliente ha cortado o la prueba ha cerrado el puerto.
                    }
                }
            });
            assertThat(gateway("https://127.0.0.1:" + plain.getLocalPort() + "/deliveries", LONG).deliver(delivery))
                    .isEqualTo(DeliveryResult.unavailable());
        }
    }

    @Test
    void keepsAnInterruptedCallUncertainAndPreservesTheInterruption() {
        endpoint.reply = HttpGatewayTest::awaitDisconnection;
        Thread.currentThread().interrupt();
        var result = deliver(LONG);
        assertThat(Thread.interrupted()).isTrue();
        assertThat(result).isEqualTo(DeliveryResult.unreadable());
    }

    private DeliveryResult deliver(Duration responseTimeout) {
        return gateway(endpoint.url("/deliveries"), responseTimeout).deliver(delivery);
    }

    private static HttpGateway gateway(String url, Duration responseTimeout) {
        var destinations = new HashMap<Provider, HttpProviders.Destination>();
        for (var provider : Provider.values()) {
            destinations.put(provider, new HttpProviders.Destination(url, "token-" + provider));
        }
        return new HttpGateway(new HttpProviders(CONNECT, responseTimeout, DataSize.ofBytes(LIMIT), true, destinations),
                JsonMapper.builder().build());
    }

    private static String response(int status, String headers, String body) {
        return "HTTP/1.1 " + status + " X\r\n" + headers + "Content-Length: " + body.length() + "\r\n\r\n" + body;
    }

    private static void write(Socket socket, String text) throws IOException {
        socket.getOutputStream().write(text.getBytes(UTF_8));
        socket.getOutputStream().flush();
    }

    /** Repite el fragmento hasta que el cliente cierra la conexión. */
    private static void drip(Socket socket, String text, long pause) throws IOException, InterruptedException {
        while (true) {
            write(socket, text);
            Thread.sleep(pause);
        }
    }

    private static void awaitDisconnection(Socket socket) throws IOException {
        if (socket.getInputStream().read() < 0) {
            throw new IOException("Conexión cerrada por el cliente");
        }
    }

    private interface Reply {
        void to(Socket socket) throws IOException, InterruptedException;
    }

    private record Request(String line, Map<String, String> headers, String body) {}

    /** Proveedor mínimo sobre TCP. Permite cortar o retrasar la respuesta en cualquier punto. */
    private static class Endpoint implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        final List<Request> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch disconnected = new CountDownLatch(1);
        volatile Reply reply;
        volatile boolean keepAlive;

        Endpoint() throws IOException {
            Thread.ofVirtual().start(() -> {
                while (true) {
                    try {
                        var socket = server.accept();
                        Thread.ofVirtual().start(() -> serve(socket));
                    } catch (IOException ex) {
                        return;
                    }
                }
            });
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getLocalPort() + path;
        }

        private void serve(Socket socket) {
            try (socket) {
                do {
                    requests.add(read(socket));
                    reply.to(socket);
                } while (keepAlive);
            } catch (IOException | InterruptedException ex) {
                disconnected.countDown();
            }
        }

        private static Request read(Socket socket) throws IOException {
            var input = socket.getInputStream();
            var head = new ByteArrayOutputStream();
            while (!head.toString(UTF_8).endsWith("\r\n\r\n")) {
                int next = input.read();
                if (next < 0) throw new IOException("Petición incompleta");
                head.write(next);
            }
            var lines = head.toString(UTF_8).strip().split("\r\n");
            var headers = new HashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                var parts = lines[i].split(": ", 2);
                headers.put(parts[0].toLowerCase(), parts[1]);
            }
            int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
            return new Request(lines[0], headers, new String(input.readNBytes(length), UTF_8));
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
