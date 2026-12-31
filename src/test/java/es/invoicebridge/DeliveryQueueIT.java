package es.invoicebridge;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.integrations.api.DeliveryResult.*;
import static es.invoicebridge.integrations.api.Provider.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Trabajadores y solicitudes simultáneas sobre PostgreSQL. Los trabajadores solo se ponen en marcha donde se indica. */
@SpringBootTest(properties = "bridge.delivery.poll-interval=50ms")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class DeliveryQueueIT extends PostgresTestSupport {
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private final List<DeliveryRequest> calls = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired QueueDriver queue;
    @MockitoBean DeliveryGateway gateway;
    private long customer;

    private interface Attempt {
        DeliveryResult run(DeliveryRequest request) throws Exception;
    }

    @BeforeEach
    void stopWorkersAndEmptyTheQueue() throws Exception {
        queue.stop();
        jdbc.update("delete from delivery");
        when(gateway.mode()).thenReturn("HTTP");
        deliver(request -> accepted("r-" + request.key()));
        long company = create("/api/companies", "{\"name\":\"Cola\"}");
        accounts.include(company);
        customer = create("/api/customers",
                "{\"companyId\":" + company + ",\"name\":\"Cliente\",\"email\":\"cliente@example.org\"}");
    }

    @AfterEach
    void stopWorkers() {
        queue.stop();
        threads.shutdownNow();
    }

    @Test
    void twoWorkersRunDifferentJobsAtTheSameTime() throws Exception {
        long first = queued(SUCCESS);
        long second = queued(SUCCESS);
        // Ninguna llamada termina hasta que los dos trabajadores han reclamado y confirmado su reserva.
        var both = new CyclicBarrier(2);
        deliver(request -> {
            both.await(10, SECONDS);
            return accepted("r-" + request.key());
        });
        var workers = List.of(work(SUCCESS), work(SUCCESS));
        for (var worker : workers) {
            assertThat(worker.get(15, SECONDS)).isTrue();
        }
        assertThat(calls).extracting(DeliveryRequest::key).containsExactlyInAnyOrder(key(first), key(second));
        assertInvoice(first, "SENT", 1);
        assertInvoice(second, "SENT", 1);
    }

    @Test
    void aWorkerSkipsAJobLockedByAnother() throws Exception {
        long first = queued(SUCCESS);
        queue.advance(Duration.ofSeconds(1));
        long second = queued(SUCCESS);
        transactions.executeWithoutResult(tx -> {
            jdbc.queryForObject("select id from delivery where invoice_id = ? for update", Long.class, first);
            assertThat(completed(work(SUCCESS))).isTrue();
            assertThat(completed(work(SUCCESS))).isFalse();
        });
        assertInvoice(first, "QUEUED", 0);
        assertInvoice(second, "SENT", 1);
        assertThat(queue.run(SUCCESS)).isTrue();
        assertInvoice(first, "SENT", 1);
    }

    @Test
    void aSingleJobRunsInOnlyOneOfTwoWorkers() throws Exception {
        long id = queued(SUCCESS);
        var gate = new CountDownLatch(1);
        deliver(request -> {
            gate.await(10, SECONDS);
            return accepted("r-1");
        });
        var workers = List.of(work(SUCCESS), work(SUCCESS));
        await().atMost(Duration.ofSeconds(10)).until(() -> workers.stream().anyMatch(Future::isDone) && !calls.isEmpty());
        assertInvoice(id, "PROCESSING", 0);
        gate.countDown();
        assertThat(List.of(completed(workers.getFirst()), completed(workers.getLast()))).containsExactlyInAnyOrder(true, false);
        assertThat(calls).hasSize(1);
        assertInvoice(id, "SENT", 1);
        assertThat(actions(id)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
    }

    @Test
    void severalWorkersEmptyTheQueueRunningEachJobOnce() throws Exception {
        var invoices = new ArrayList<Long>();
        for (int i = 0; i < 24; i++) {
            invoices.add(queued(SUCCESS));
        }
        var start = new CyclicBarrier(4);
        var workers = new ArrayList<Future<Integer>>();
        for (int i = 0; i < 4; i++) {
            workers.add(threads.submit(() -> {
                start.await(10, SECONDS);
                int executed = 0;
                while (queue.run(SUCCESS)) {
                    executed++;
                }
                return executed;
            }));
        }
        assertThat(workers.stream().mapToInt(DeliveryQueueIT::completed).sum()).isEqualTo(24);
        assertThat(calls).extracting(DeliveryRequest::key).hasSize(24).doesNotHaveDuplicates();
        for (long id : invoices) {
            assertInvoice(id, "SENT", 1);
            assertThat(actions(id)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
        }
    }

    /** La reclamación y el registro bloquean la entrega y después la factura, que es lo único que bloquea la solicitud. */
    @Test
    void aRequestDuringAClaimOrARecordDoesNotDeadlock() throws Exception {
        long id = queued(SUCCESS);
        var called = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        deliver(request -> {
            called.countDown();
            gate.await(20, SECONDS);
            return accepted("r-1");
        });
        var worker = new ArrayList<Future<Boolean>>();
        assertThat(completed(requestWhileTheInvoiceIsLocked(id, () -> worker.add(work(SUCCESS))))).isEqualTo(409);
        assertThat(called.await(10, SECONDS)).isTrue();
        assertInvoice(id, "PROCESSING", 0);
        assertThat(jdbc.queryForObject("select lease_until from delivery where invoice_id = ?", Timestamp.class, id))
                .isEqualTo(Timestamp.from(queue.now().plus(LEASE)));
        assertThat(completed(requestWhileTheInvoiceIsLocked(id, gate::countDown))).isEqualTo(409);
        assertThat(completed(worker.getFirst())).isTrue();
        assertInvoice(id, "SENT", 1);
        assertThat(calls).hasSize(1);
        assertThat(actions(id)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
    }

    /** Retiene la factura hasta que el trabajador, con la entrega bloqueada, y una solicitud esperan por ella. */
    private Future<Integer> requestWhileTheInvoiceIsLocked(long id, Runnable worker) {
        return transactions.execute(tx -> {
            jdbc.queryForObject("select id from invoice where id = ? for update", Long.class, id);
            worker.run();
            awaitBlocked(1);
            assertThat(jdbc.queryForList("select id from delivery where invoice_id = ? for update skip locked", id))
                    .as("entrega bloqueada por el trabajador").isEmpty();
            var request = threads.submit(() -> send(id, SUCCESS));
            awaitBlocked(2);
            // La espera por el bloqueo no debe consumir la reserva.
            queue.advance(LEASE.dividedBy(2));
            return request;
        });
    }

    private void awaitBlocked(long connections) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbc.queryForObject("""
                select count(*) from pg_stat_activity
                where datname = current_database() and wait_event_type = 'Lock' and query ilike '%invoice%'
                """, Long.class)).isEqualTo(connections));
    }

    /**
     * Solicitudes, reclamaciones, recuperaciones y confirmaciones tardías compiten por la misma factura.
     * Cada solicitud aceptada termina con un rechazo definitivo, por lo que debe dejar un único intento registrado.
     */
    @RepeatedTest(3)
    void competingRequestsAndRecoveriesRecordOneAttemptPerRequest() throws Exception {
        long id = invoice();
        int target = 40;
        var accepted = new AtomicInteger();
        var turn = new AtomicInteger();
        deliver(request -> {
            if (turn.incrementAndGet() % 3 == 0) {
                // La reserva vence con la llamada en curso. La recupera otro trabajador o este mismo hilo.
                queue.advance(LEASE);
                queue.run(SUCCESS);
            }
            return rejected();
        });
        var competitors = new ArrayList<Future<?>>();
        for (int i = 0; i < 2; i++) {
            competitors.add(threads.submit(() -> {
                while (accepted.get() < target) {
                    int status = send(id, SUCCESS);
                    assertThat(status).isIn(202, 409);
                    if (status == 202) {
                        accepted.incrementAndGet();
                    }
                }
                return null;
            }));
        }
        for (int i = 0; i < 3; i++) {
            competitors.add(threads.submit(() -> {
                while (accepted.get() < target) {
                    queue.run(SUCCESS);
                }
            }));
        }
        for (var competitor : competitors) {
            competitor.get(60, SECONDS);
        }
        queue.finish();

        assertInvoice(id, "FAILED", accepted.get());
        var actions = actions(id);
        assertThat(actions).hasSize(2 * accepted.get());
        for (int i = 0; i < actions.size(); i++) {
            assertThat(actions.get(i)).isEqualTo(i % 2 == 0 ? "QUEUE_SUCCESS" : "SEND_SUCCESS_FAILED");
        }
        // Hubo más llamadas que intentos registrados porque se recuperaron reservas vencidas.
        assertThat(calls).hasSizeGreaterThan(accepted.get());
        assertThat(calls).extracting(DeliveryRequest::key).containsOnly(key(id));
        assertThat(calls).extracting(DeliveryRequest::attempt).containsOnly(1);
    }

    @Test
    void aBlockedProviderDoesNotDelayTheOthers() throws Exception {
        var gate = block(SUCCESS);
        var slow = List.of(queued(SUCCESS), queued(SUCCESS), queued(SUCCESS));
        queue.start();
        try {
            // Los dos hilos de SUCCESS esperan respuesta y su tercer trabajo sigue en la cola.
            await().atMost(Duration.ofSeconds(10)).until(() -> calls.size() == 2);
            long other = queued(RECOVER);
            awaitInvoice(other, "SENT", 1);
            assertThat(slow.stream().map(this::status)).containsExactlyInAnyOrder("PROCESSING", "PROCESSING", "QUEUED");
        } finally {
            gate.countDown();
        }
        for (long id : slow) {
            awaitInvoice(id, "SENT", 1);
        }
        assertThat(calls).hasSize(4);
    }

    @Test
    void stoppingRecordsTheAttemptInProgressAndLeavesTheRestForTheNextStart() throws Exception {
        var gate = block(SUCCESS);
        var invoices = List.of(queued(SUCCESS), queued(SUCCESS), queued(SUCCESS));
        queue.start();
        await().atMost(Duration.ofSeconds(10)).until(() -> calls.size() == 2);
        var stop = CompletableFuture.runAsync(queue::stop, threads);
        try {
            await().atMost(Duration.ofSeconds(10)).until(() -> !queue.isRunning());
            assertThat(stop).isNotDone();
        } finally {
            gate.countDown();
        }
        stop.get(10, SECONDS);
        assertThat(calls).hasSize(2);
        assertThat(invoices.stream().map(this::status)).containsExactlyInAnyOrder("SENT", "SENT", "QUEUED");
        long pending = invoices.stream().filter(id -> status(id).equals("QUEUED")).findFirst().orElseThrow();
        assertThat(jdbc.queryForMap("select status, attempt, lease_until, next_run_at <= ? as due from delivery "
                + "where invoice_id = ?", Timestamp.from(queue.now()), pending))
                .containsEntry("status", "ACTIVE").containsEntry("attempt", 1)
                .containsEntry("lease_until", null).containsEntry("due", true);

        queue.start();
        for (long id : invoices) {
            awaitInvoice(id, "SENT", 1);
        }
        assertThat(calls).hasSize(3);
    }

    @Test
    void workersContinueAfterAnUnexpectedErrorAndRecoverAnUnrecordedResult() throws Exception {
        long broken = queued(SUCCESS);
        long unrecorded = queued(SUCCESS);
        long healthy = queued(SUCCESS);
        var failure = new AtomicInteger(1);
        deliver(request -> {
            if (request.key().equals(key(broken)) && failure.getAndDecrement() > 0) {
                throw new IllegalStateException("error del adaptador");
            }
            return accepted("r-" + request.key());
        });
        jdbc.execute("alter table operation add constraint reject_sent check "
                + "(resource_id <> " + unrecorded + " or action <> 'SEND_SUCCESS_SENT')");
        try {
            queue.start();
            awaitInvoice(healthy, "SENT", 1);
            awaitInvoice(broken, "RETRY_WAIT", 1);
            await().atMost(Duration.ofSeconds(10))
                    .until(() -> calls.stream().anyMatch(request -> request.key().equals(key(unrecorded))));
            // Parar espera a los intentos en curso, por lo que el registro ya ha fallado.
            queue.stop();
            assertInvoice(unrecorded, "PROCESSING", 0);
            assertThat(actions(unrecorded)).containsExactly("QUEUE_SUCCESS");
        } finally {
            jdbc.execute("alter table operation drop constraint reject_sent");
        }
        queue.start();
        queue.advance(LEASE);
        awaitInvoice(broken, "SENT", 2);
        awaitInvoice(unrecorded, "SENT", 1);
        assertThat(actions(broken)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_UNCERTAIN", "SEND_SUCCESS_SENT");
        assertThat(actions(unrecorded)).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
        assertThat(calls).filteredOn(request -> request.key().equals(key(unrecorded))).hasSize(2)
                .extracting(DeliveryRequest::attempt).containsOnly(1);
    }

    private void deliver(Attempt attempt) {
        doAnswer(call -> {
            DeliveryRequest request = call.getArgument(0);
            calls.add(request);
            return attempt.run(request);
        }).when(gateway).deliver(any());
    }

    /** Las llamadas a este proveedor no terminan hasta abrir la compuerta. */
    private CountDownLatch block(Provider provider) {
        var gate = new CountDownLatch(1);
        deliver(request -> {
            if (request.provider() == provider) {
                assertThat(gate.await(20, SECONDS)).isTrue();
            }
            return accepted("r-" + request.key());
        });
        return gate;
    }

    private Future<Boolean> work(Provider provider) {
        return threads.submit(() -> queue.run(provider));
    }

    private static <T> T completed(Future<T> future) {
        try {
            return future.get(15, SECONDS);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private long invoice() throws Exception {
        return create("/api/invoices", "{\"customerId\":" + customer + ",\"number\":\"" + UUID.randomUUID() + "\",\"amount\":42.75}");
    }

    private long queued(Provider provider) throws Exception {
        long id = invoice();
        assertThat(send(id, provider)).isEqualTo(202);
        return id;
    }

    private int send(long id, Provider provider) throws Exception {
        return mvc.perform(post("/api/invoices/{id}/send", id).header(AUTHORIZATION, accounts.admin())
                .contentType(APPLICATION_JSON).content("{\"provider\":\"" + provider + "\"}")).andReturn().getResponse().getStatus();
    }

    private void awaitInvoice(long id, String status, int attempts) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertInvoice(id, status, attempts));
    }

    private void assertInvoice(long id, String status, int attempts) {
        assertThat(jdbc.queryForMap("select status, attempts from invoice where id = ?", id))
                .containsEntry("status", status).containsEntry("attempts", attempts);
    }

    private String status(long id) {
        return jdbc.queryForObject("select status from invoice where id = ?", String.class, id);
    }

    private UUID key(long id) {
        return jdbc.queryForObject("select idempotency_key from delivery where invoice_id = ?", UUID.class, id);
    }

    private List<String> actions(long id) {
        return jdbc.queryForList("select action from operation where resource_id = ? "
                + "and action similar to '(QUEUE|SEND)%' order by id", String.class, id);
    }

    private long create(String url, String json) throws Exception {
        var response = mvc.perform(post(url).header(AUTHORIZATION, accounts.admin())
                .contentType(APPLICATION_JSON).content(json)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(201);
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }
}
