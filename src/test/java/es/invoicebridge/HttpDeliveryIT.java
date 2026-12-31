package es.invoicebridge;

import com.github.dockerjava.api.model.ExposedPort;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import tools.jackson.databind.ObjectMapper;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Entrega de extremo a extremo con PostgreSQL y la imagen real de los simuladores. */
@SpringBootTest(properties = {"bridge.delivery.mode=http", "bridge.delivery.http.allow-plaintext=true"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
class HttpDeliveryIT extends PostgresTestSupport {
    private static final ImageFromDockerfile IMAGE = new ImageFromDockerfile()
            .withFileFromPath(".", Path.of("simulator"));
    @Container
    static final Simulator success = new Simulator("SUCCESS");
    @Container
    static final Simulator fail = new Simulator("FAIL");
    @Container
    static final Simulator recover = new Simulator("RECOVER");
    private static final Relay relay = new Relay(success);

    @DynamicPropertySource
    static void destinations(DynamicPropertyRegistry registry) {
        String prefix = "bridge.delivery.http.providers.";
        registry.add(prefix + "success.url", () -> "http://127.0.0.1:" + relay.server.getAddress().getPort() + "/deliveries");
        registry.add(prefix + "success.token", () -> success.token);
        registry.add(prefix + "fail.url", fail::url);
        registry.add(prefix + "fail.token", () -> fail.token);
        registry.add(prefix + "recover.url", recover::url);
        registry.add(prefix + "recover.token", () -> recover.token);
    }

    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    private long customer;

    @BeforeEach
    void createCustomer() throws Exception {
        relay.reset();
        long company = create("/api/companies", "{\"name\":\"Red\"}");
        accounts.include(company);
        customer = create("/api/customers",
                "{\"companyId\":" + company + ",\"name\":\"Cliente\",\"email\":\"cliente@example.org\"}");
    }

    @AfterAll
    static void stopRelay() {
        relay.server.stop(0);
    }

    @Test
    void deliversThroughEachProviderAndIsolatesAnOutageOfFail() throws Exception {
        long direct = invoice("F-1");
        expect(direct, "SUCCESS", "SENT", 1);
        assertConfirmed(direct, success);
        var request = relay.requests.getFirst();
        assertThat(relay.requests).hasSize(1);
        assertThat(request.headers()).containsEntry("Authorization", "Bearer " + success.token);
        assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree("""
                {"invoiceId":"%s","number":"F-1","amount":42.75,"currency":"EUR"}
                """.formatted(delivery(direct).get("invoice_reference"))));

        long recovered = invoice("F-2");
        expect(recovered, "RECOVER", "SENT", 2);
        assertThat(actions(recovered)).containsExactly("SEND_RECOVER_FAILED", "SEND_RECOVER_SENT");
        assertConfirmed(recovered, recover);

        long failed = invoice("F-3");
        expect(failed, "FAIL", "FAILED", 3);
        assertThat(fail.receipts()).isEmpty();

        // FAIL no vuelve a iniciarse. Ninguna otra prueba de esta clase lo necesita.
        fail.stop();
        expect(failed, "FAIL", "FAILED", 6);
        assertThat(actions(failed)).hasSize(6).containsOnly("SEND_FAIL_FAILED");
        expect(failed, "SUCCESS", "SENT", 7);
        assertThat(jdbc.queryForObject("select receipt_id from delivery where invoice_id=? and provider='SUCCESS'",
                String.class, failed)).isIn(success.receipts().values());
    }

    @Test
    void repeatsALostResponseWithTheSameKeyWithinTheRequest() throws Exception {
        long id = invoice("F-1");
        relay.losses.set(1);
        expect(id, "SUCCESS", "SENT", 2);
        assertThat(actions(id)).containsExactly("SEND_SUCCESS_UNCERTAIN", "SEND_SUCCESS_SENT");
        assertThat(relay.statuses).containsExactly(201, 200);
        assertConfirmed(id, success);
        assertSameDelivery(2);
    }

    @Test
    void reconcilesTheOriginalReceiptAfterLosingEveryResponseAndRestartingTheProvider() throws Exception {
        long id = invoice("F-1");
        relay.losses.set(3);
        expect(id, "SUCCESS", "FAILED", 3);
        assertThat(actions(id)).hasSize(3).containsOnly("SEND_SUCCESS_UNCERTAIN");
        String receipt = success.receipts().get(key(id));
        assertThat(receipt).isNotNull();
        send(id, "RECOVER").andExpect(status().isConflict());

        success.restart();
        assertThat(success.receipts()).containsEntry(key(id), receipt);
        expect(id, "SUCCESS", "SENT", 4);
        assertThat(delivery(id)).containsEntry("receipt_id", receipt);
        assertThat(relay.statuses).containsExactly(201, 200, 200, 200);
        assertThat(recover.receipts()).doesNotContainKey(key(id));
        assertConfirmed(id, success);
        assertSameDelivery(4);
    }

    @Test
    void recoversAnAcceptedDeliveryWhoseConfirmationWasNeverRecorded() throws Exception {
        long id = invoice("F-1");
        jdbc.execute("alter table operation add constraint reject_sent check "
                + "(resource_id <> " + id + " or action <> 'SEND_SUCCESS_SENT')");
        try {
            send(id, "SUCCESS").andExpect(status().isConflict());
        } finally {
            jdbc.execute("alter table operation drop constraint reject_sent");
        }
        assertInvoice(id, "PENDING", 0);
        assertThat(actions(id)).isEmpty();
        String receipt = success.receipts().get(key(id));
        assertThat(receipt).isNotNull();
        send(id, "SUCCESS").andExpect(status().isConflict());
        assertThat(relay.requests).hasSize(1);

        assertThat(jdbc.update("update delivery set lease_until=now() - interval '1 second' "
                + "where invoice_id=? and lease_until > now()", id)).isEqualTo(1);
        send(id, "RECOVER").andExpect(status().isConflict());
        expect(id, "SUCCESS", "SENT", 1);
        assertThat(delivery(id)).containsEntry("receipt_id", receipt);
        assertSameDelivery(2);
    }

    @Test
    void keepsTheOriginalReceiptWhenTheSameKeyCarriesOtherContent() throws Exception {
        long id = invoice("F-1");
        relay.losses.set(3);
        expect(id, "SUCCESS", "FAILED", 3);
        String receipt = success.receipts().get(key(id));

        // La API no permite modificar facturas. El cambio directo provoca el conflicto en el proveedor.
        jdbc.update("update invoice set amount=99 where id=?", id);
        expect(id, "SUCCESS", "FAILED", 4);
        assertThat(relay.statuses).endsWith(409);
        assertThat(actions(id)).hasSize(4).containsOnly("SEND_SUCCESS_UNCERTAIN");
        assertThat(success.receipts()).containsEntry(key(id), receipt);
        assertThat(delivery(id)).containsEntry("status", "ACTIVE").containsEntry("uncertain", true);
        send(id, "RECOVER").andExpect(status().isConflict());

        jdbc.update("update invoice set amount=42.75 where id=?", id);
        expect(id, "SUCCESS", "SENT", 5);
        assertThat(delivery(id)).containsEntry("receipt_id", receipt);
    }

    @Test
    void acceptsOnlyOneOfTwoSimultaneousRequests() throws Exception {
        long id = invoice("F-1");
        int before = success.receipts().size();
        relay.gate = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var requests = List.of(workers.submit(() -> attempt(id)), workers.submit(() -> attempt(id)));
            try {
                // La solicitud aceptada queda esperando al proveedor mientras la otra recibe el conflicto.
                await().atMost(Duration.ofSeconds(15)).until(() -> !relay.requests.isEmpty()
                        && requests.stream().filter(Future::isDone).count() == 1);
                assertInvoice(id, "PENDING", 0);
                assertThat(jdbc.queryForObject("""
                        select count(*) from pg_stat_activity
                        where datname=current_database() and state like 'idle in transaction%'
                        """, Long.class)).isZero();
            } finally {
                relay.gate.countDown();
            }
            assertThat(List.of(requests.getFirst().get(15, TimeUnit.SECONDS),
                    requests.getLast().get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        }
        assertInvoice(id, "SENT", 1);
        assertThat(actions(id)).containsExactly("SEND_SUCCESS_SENT");
        assertThat(relay.requests).hasSize(1);
        assertThat(success.receipts()).hasSize(before + 1);
        assertConfirmed(id, success);
    }

    @Test
    void simulatorValidatesEachRequestAndKeepsTheFirstReceipt() throws Exception {
        try (var simulator = new Simulator("SUCCESS")) {
            simulator.start();
            String key = UUID.randomUUID().toString();
            String document = """
                    {"invoiceId":"%s","number":"F-1","amount":1.50,"currency":"EUR"}""".formatted(UUID.randomUUID());
            var accepted = simulator.call(key, simulator.token, document);
            assertThat(accepted.statusCode()).isEqualTo(201);
            assertThat(simulator.call(key, simulator.token, document.replace("1.50", "1.5")).body())
                    .isEqualTo(accepted.body());
            assertThat(simulator.call(key, simulator.token, document.replace("1.50", "2")).statusCode()).isEqualTo(409);
            assertThat(simulator.call(key, "otra", document).statusCode()).isEqualTo(401);
            assertThat(simulator.call("clave", simulator.token, document).statusCode()).isEqualTo(400);
            for (String invalid : List.of("", "{", "[]", document.replace("EUR", "USD"), document.replace("1.50", "0"),
                    document.replace("1.50", "\"1.50\""), document.replace("}", ",\"customerId\":1}"))) {
                assertThat(simulator.call(UUID.randomUUID().toString(), simulator.token, invalid).statusCode())
                        .as(invalid).isEqualTo(422);
            }
            assertThat(simulator.call(key, simulator.token, document).body()).isEqualTo(accepted.body());
            assertThat(simulator.receipts()).hasSize(1);
        }
    }

    @Test
    void simulatorSurvivesADeeplyNestedDocument() throws Exception {
        try (var simulator = new Simulator("SUCCESS")) {
            simulator.start();
            assertThat(simulator.call(UUID.randomUUID().toString(), simulator.token, "[".repeat(60_000)).statusCode())
                    .isIn(413, 422);
            assertThat(simulator.receipts()).isEmpty();
        }
    }

    private void assertConfirmed(long id, Simulator simulator) throws Exception {
        assertThat(delivery(id)).containsEntry("status", "SENT").containsEntry("gateway", "HTTP")
                .containsEntry("receipt_id", simulator.receipts().get(key(id)));
    }

    /** Todas las llamadas de la prueba repiten la clave y el contenido. */
    private void assertSameDelivery(int calls) {
        assertThat(relay.requests).hasSize(calls).containsOnly(relay.requests.getFirst());
    }

    private Map<String, Object> delivery(long id) {
        return jdbc.queryForMap("select * from delivery where invoice_id=?", id);
    }

    private String key(long id) {
        return delivery(id).get("idempotency_key").toString();
    }

    private void assertInvoice(long id, String status, int attempts) {
        assertThat(jdbc.queryForMap("select status, attempts from invoice where id=?", id))
                .containsEntry("status", status).containsEntry("attempts", attempts);
    }

    private List<String> actions(long id) {
        return jdbc.queryForList("select action from operation where resource_id=? and action like 'SEND%' order by id",
                String.class, id);
    }

    private long invoice(String number) throws Exception {
        return create("/api/invoices",
                "{\"customerId\":" + customer + ",\"number\":\"" + number + "\",\"amount\":42.75}");
    }

    private void expect(long id, String provider, String status, int attempts) throws Exception {
        send(id, provider).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.attempts").value(attempts));
        assertInvoice(id, status, attempts);
    }

    private int attempt(long id) throws Exception {
        return send(id, "SUCCESS").andReturn().getResponse().getStatus();
    }

    private ResultActions send(long id, String provider) throws Exception {
        return write("/api/invoices/" + id + "/send", "{\"provider\":\"" + provider + "\"}");
    }

    private long create(String path, String json) throws Exception {
        var response = write(path, json).andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private ResultActions write(String path, String json) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, accounts.admin()).contentType(APPLICATION_JSON).content(json));
    }

    static class Simulator extends GenericContainer<Simulator> {
        private static final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        final String token = UUID.randomUUID().toString();

        Simulator(String mode) {
            super(IMAGE);
            withEnv(Map.of("MODE", mode, "TOKEN", token)).withExposedPorts(8080);
        }

        /** Consulta el puerto publicado en cada llamada porque Docker lo cambia al reiniciar. */
        String url() {
            var ports = getCurrentContainerInfo().getNetworkSettings().getPorts().getBindings();
            return "http://" + getHost() + ":" + ports.get(ExposedPort.tcp(8080))[0].getHostPortSpec() + "/deliveries";
        }

        HttpResponse<String> call(String key, String credential, String body) throws IOException, InterruptedException {
            return client.send(HttpRequest.newBuilder(URI.create(url())).timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + credential).header("Idempotency-Key", key)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }

        /** Recibos guardados por clave, leídos de la base del simulador. */
        Map<String, String> receipts() throws IOException, InterruptedException {
            var output = execInContainer("python", "-I", "-c", """
                    import sqlite3
                    for row in sqlite3.connect("/data/receipts.db").execute("select key, receipt_id from receipt"):
                        print(*row)
                    """);
            assertThat(output.getExitCode()).as(output.getStderr()).isZero();
            var receipts = new HashMap<String, String>();
            output.getStdout().lines().map(line -> line.split(" ")).forEach(row -> receipts.put(row[0], row[1]));
            return receipts;
        }

        void restart() {
            getDockerClient().restartContainerCmd(getContainerId()).exec();
            await().atMost(Duration.ofSeconds(20)).ignoreExceptions()
                    .until(() -> call("", "", "").statusCode() == 401);
        }
    }

    private record Received(Map<String, String> headers, String body) {}

    /** Intermediario entre la aplicación y SUCCESS. Retiene llamadas o pierde respuestas ya aceptadas. */
    private static class Relay {
        final HttpServer server;
        final Simulator target;
        final List<Received> requests = new CopyOnWriteArrayList<>();
        final List<Integer> statuses = new CopyOnWriteArrayList<>();
        final AtomicInteger losses = new AtomicInteger();
        volatile CountDownLatch gate;

        Relay(Simulator target) {
            this.target = target;
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/deliveries", this::forward);
            server.start();
        }

        void reset() {
            requests.clear();
            statuses.clear();
            losses.set(0);
            gate = new CountDownLatch(0);
        }

        private void forward(HttpExchange exchange) throws IOException {
            try (exchange) {
                var headers = new HashMap<String, String>();
                exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, String.join(",", values)));
                String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                requests.add(new Received(headers, body));
                gate.await();
                var response = target.call(headers.get("Idempotency-key"),
                        headers.get("Authorization").substring("Bearer ".length()), body);
                statuses.add(response.statusCode());
                if (losses.getAndUpdate(count -> Math.max(0, count - 1)) > 0) {
                    return;
                }
                byte[] answer = response.body().getBytes(UTF_8);
                exchange.sendResponseHeaders(response.statusCode(), answer.length == 0 ? -1 : answer.length);
                exchange.getResponseBody().write(answer);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
