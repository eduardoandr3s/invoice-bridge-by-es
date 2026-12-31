package es.invoicebridge;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.invoices.internal.QueueDriver;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import static es.invoicebridge.integrations.api.DeliveryResult.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Plazos, reserva y conciliación de la cola con un proveedor que devuelve los resultados indicados en cada prueba. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:delivery;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "bridge.delivery.workers=0"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({JwtIssuer.class, QueueDriver.class})
class DeliveryApiTest {
    private static final Duration LEASE = Duration.ofSeconds(30);
    /** Precisión de las fechas en la base de datos. */
    private static final Duration TICK = Duration.ofNanos(1000);

    private final JwtIssuer.Accounts accounts = new JwtIssuer.Accounts();
    private final List<DeliveryRequest> calls = new ArrayList<>();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired QueueDriver queue;
    @MockitoBean DeliveryGateway gateway;
    private long company;
    private long id;
    /** Estado que dejó otro trabajador justo antes de que el primero termine su llamada. */
    private volatile List<Object> takeover;
    private volatile Throwable failure;

    @BeforeEach
    void createInvoice() throws Exception {
        jdbc.update("delete from delivery");
        jdbc.update("delete from delivery_turn");
        company = create("/api/companies", "{\"name\":\"Entrega\"}");
        accounts.include(company);
        long customer = create("/api/customers",
                "{\"companyId\":" + company + ",\"name\":\"Cliente\",\"email\":\"cliente@example.org\"}");
        id = create("/api/invoices", "{\"customerId\":" + customer + ",\"number\":\"F-1\",\"amount\":42.75}");
        when(gateway.mode()).thenReturn("HTTP");
    }

    /** El trabajador registra cualquier error del adaptador como intento incierto, también los de estas pruebas. */
    @AfterEach
    void rethrowFailuresInsideTheProvider() {
        if (failure != null) {
            throw new AssertionError("Fallo durante la llamada al proveedor", failure);
        }
    }

    @Test
    void storesTheRequestWithoutCallingTheProvider() throws Exception {
        answer();
        send(Provider.SUCCESS).andExpect(status().isAccepted())
                .andExpect(header().string("Location", "/api/invoices/" + id))
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.attempts").value(0));
        assertThat(queue.isRunning()).isFalse();
        assertInvoice("QUEUED", 0);
        assertThat(delivery()).containsEntry("status", "ACTIVE").containsEntry("gateway", "HTTP")
                .containsEntry("company_id", company).containsEntry("actor", "admin").containsEntry("attempt", 1)
                .containsEntry("uncertain", false).containsEntry("lease_until", null)
                .containsEntry("next_run_at", now());
        assertThat(actions()).containsExactly("QUEUE_SUCCESS");
    }

    @Test
    void waitsFiveAndThirtySecondsBetweenAttemptsByDefault() throws Exception {
        during(() -> {
            // La espera cuenta desde el registro del intento, no desde su inicio.
            queue.advance(Duration.ofSeconds(3));
            return unavailable();
        });
        send(Provider.FAIL).andExpect(status().isAccepted());
        assertThat(queue.run(Provider.FAIL)).isTrue();
        assertInvoice("RETRY_WAIT", 1);

        answer(unavailable(), unavailable());
        assertWaits(Duration.ofSeconds(5));
        assertInvoice("RETRY_WAIT", 2);
        assertWaits(Duration.ofSeconds(30));
        assertInvoice("FAILED", 3);
        assertThat(calls).extracting(DeliveryRequest::attempt).containsExactly(1, 2, 3);
        assertThat(actions()).containsExactly("QUEUE_FAIL", "SEND_FAIL_FAILED", "SEND_FAIL_FAILED", "SEND_FAIL_FAILED");
        assertThat(delivery()).containsEntry("status", "FAILED").containsEntry("active_invoice_id", null)
                .containsEntry("lease_until", null).containsEntry("next_run_at", null).containsEntry("receipt_id", null);
        assertIdle();
    }

    @Test
    void rejectsAnotherRequestInEveryActiveState() throws Exception {
        send(Provider.RECOVER).andExpect(status().isAccepted());
        assertBusy("QUEUED", 0);
        during(() -> {
            assertBusy("PROCESSING", 0);
            return unavailable();
        });
        queue.run(Provider.RECOVER);
        assertBusy("RETRY_WAIT", 1);
        queue.advance(Duration.ofSeconds(5));
        assertBusy("RETRY_WAIT", 1);

        answer(accepted("r-1"));
        queue.finish();
        assertInvoice("SENT", 2);
        assertThat(calls).hasSize(2);
        var sent = state();
        for (var provider : Provider.values()) {
            send(provider).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("Factura ya enviada"));
        }
        assertThat(state()).isEqualTo(sent);
    }

    @Test
    void stopsAfterADefinitiveRejection() throws Exception {
        answer(rejected());
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        assertThat(queue.run(Provider.SUCCESS)).isTrue();
        assertInvoice("FAILED", 1);
        assertThat(delivery()).containsEntry("status", "FAILED").containsEntry("next_run_at", null);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_FAILED");
        assertIdle();
    }

    @Test
    void keepsTheDeliveryUncertainUntilTheSameProviderReturnsAReceipt() throws Exception {
        answer(noResponse(), unavailable(), unavailable());
        expect(Provider.SUCCESS, "FAILED", 3);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_UNCERTAIN", "SEND_SUCCESS_FAILED",
                "SEND_SUCCESS_FAILED");
        assertPending(Provider.SUCCESS);

        // Los rechazos posteriores no demuestran que el primer intento quedara sin aceptar.
        answer(rejected());
        expect(Provider.SUCCESS, "FAILED", 4);
        assertPending(Provider.SUCCESS);

        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 5);
        assertThat(calls).extracting(DeliveryRequest::key).containsOnly(calls.getFirst().key());
        // Cada solicitud reinicia el ordinal y la factura conserva el recuento.
        assertThat(calls).extracting(DeliveryRequest::attempt).containsExactly(1, 2, 3, 1, 1);
        assertThat(delivery()).containsEntry("status", "SENT").containsEntry("receipt_id", "r-1")
                .containsEntry("uncertain", false).containsEntry("active_invoice_id", null).containsEntry("next_run_at", null);
        answer();
        send(Provider.SUCCESS).andExpect(status().isConflict());
        assertInvoice("SENT", 5);
    }

    @Test
    void keepsAnUnreadableAcceptanceForReconciliation() throws Exception {
        answer(unreadable());
        expect(Provider.SUCCESS, "FAILED", 1);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_UNCERTAIN");
        assertPending(Provider.SUCCESS);
    }

    @Test
    void countsAnUnexpectedErrorAsAnUncertainAttempt() throws Exception {
        doThrow(new IllegalStateException("error del adaptador"), new StackOverflowError(), new NoClassDefFoundError())
                .when(gateway).deliver(any());
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        assertThat(queue.run(Provider.SUCCESS)).isTrue();
        assertInvoice("RETRY_WAIT", 1);
        queue.finish();
        assertInvoice("FAILED", 3);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_UNCERTAIN", "SEND_SUCCESS_UNCERTAIN",
                "SEND_SUCCESS_UNCERTAIN");
        assertPending(Provider.SUCCESS);
        assertIdle();
    }

    @Test
    void reservesEachAttemptBeforeCallingOutsideAnyTransaction() throws Exception {
        var versions = new ArrayList<Integer>();
        provide(() -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var reserved = delivery();
            assertThat(reserved).containsEntry("lease_until", now().plus(LEASE));
            versions.add((Integer) reserved.get("reservation"));
            assertInvoice("PROCESSING", versions.size() - 1);
            // La reserva vence sin que nadie la recupere. Su dueño aún puede registrar el intento y el siguiente la renueva.
            queue.advance(LEASE);
            return unavailable();
        });
        expect(Provider.FAIL, "FAILED", 3);
        assertThat(versions).hasSize(3).doesNotHaveDuplicates().isSorted();
        assertThat(delivery()).containsEntry("status", "FAILED").containsEntry("lease_until", null)
                .containsEntry("active_invoice_id", null).containsEntry("receipt_id", null);
    }

    @Test
    void recoversAnExpiredReservationWithTheSameAttemptAndKey() throws Exception {
        answer(unavailable());
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        queue.run(Provider.SUCCESS);
        queue.advance(Duration.ofSeconds(5));
        assertThat(queue.abandon(Provider.SUCCESS)).isTrue();
        var abandoned = delivery();
        assertThat(abandoned).containsEntry("attempt", 2).containsEntry("uncertain", false);

        answer(rejected());
        queue.advance(LEASE.minus(TICK));
        assertThat(queue.run(Provider.SUCCESS)).isFalse();
        queue.advance(TICK);
        // Una reserva vencida sigue siendo un trabajo activo aunque nadie la haya recuperado.
        assertBusy("PROCESSING", 1);
        assertThat(queue.run(Provider.SUCCESS)).isTrue();

        assertInvoice("FAILED", 2);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_FAILED", "SEND_SUCCESS_FAILED");
        assertThat(calls).extracting(DeliveryRequest::attempt).containsExactly(1, 2);
        assertThat(calls.getLast().key()).isEqualTo(calls.getFirst().key()).isEqualTo(abandoned.get("idempotency_key"));
        assertThat(calls.getLast().invoiceReference()).isEqualTo(abandoned.get("invoice_reference"));
        assertThat((Integer) delivery().get("reservation")).isGreaterThan((Integer) abandoned.get("reservation"));
        // La llamada interrumpida pudo entregar la factura, por lo que el rechazo posterior no la libera.
        assertPending(Provider.SUCCESS);
    }

    @Test
    void ignoresALateConfirmationAfterAnotherWorkerTookOver() throws Exception {
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        during(() -> {
            queue.advance(LEASE);
            answer(rejected());
            assertThat(queue.run(Provider.SUCCESS)).isTrue();
            assertInvoice("FAILED", 1);
            return accepted("tarde");
        });
        assertLateResultIsIgnored();
        assertInvoice("FAILED", 1);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_FAILED");
        // La primera llamada pudo entregar la factura, por lo que el rechazo de la segunda no la libera.
        assertPending(Provider.SUCCESS);
    }

    @Test
    void ignoresALateFailureAfterAnotherWorkerConfirmedTheDelivery() throws Exception {
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        during(() -> {
            queue.advance(LEASE);
            answer(accepted("r-1"));
            assertThat(queue.run(Provider.SUCCESS)).isTrue();
            assertInvoice("SENT", 1);
            return noResponse();
        });
        assertLateResultIsIgnored();
        assertInvoice("SENT", 1);
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
        assertThat(delivery()).containsEntry("status", "SENT").containsEntry("receipt_id", "r-1");
    }

    @Test
    void ignoresALateResultWhileAnotherWorkerHoldsTheReservation() throws Exception {
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        var called = new CountDownLatch(1);
        var gate = new CountDownLatch(1);
        var other = new CompletableFuture<Boolean>();
        during(() -> {
            queue.advance(LEASE);
            provide(() -> {
                called.countDown();
                assertThat(gate.await(20, TimeUnit.SECONDS)).isTrue();
                return accepted("r-1");
            });
            other.completeAsync(() -> queue.run(Provider.SUCCESS));
            assertThat(called.await(20, TimeUnit.SECONDS)).isTrue();
            return rejected();
        });
        assertLateResultIsIgnored();
        assertInvoice("PROCESSING", 0);
        gate.countDown();
        assertThat(other.get(20, TimeUnit.SECONDS)).isTrue();
        assertInvoice("SENT", 1);
        assertThat(calls).hasSize(2).containsOnly(calls.getFirst());
        assertThat(delivery()).containsEntry("receipt_id", "r-1");
        assertThat(actions()).containsExactly("QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
    }

    @Test
    void ignoresALateResultWhileTheNextAttemptOrRequestIsScheduled() throws Exception {
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        during(() -> {
            queue.advance(LEASE);
            answer(unavailable());
            assertThat(queue.run(Provider.SUCCESS)).isTrue();
            assertInvoice("RETRY_WAIT", 1);
            return accepted("tarde");
        });
        assertLateResultIsIgnored();
        assertInvoice("RETRY_WAIT", 1);

        queue.advance(Duration.ofSeconds(5));
        during(() -> {
            queue.advance(LEASE);
            answer(rejected());
            assertThat(queue.run(Provider.SUCCESS)).isTrue();
            assertInvoice("FAILED", 2);
            send(Provider.SUCCESS).andExpect(status().isAccepted());
            return accepted("tarde");
        });
        assertLateResultIsIgnored();
        assertInvoice("QUEUED", 2);
        answer(accepted("r-1"));
        queue.finish();
        assertInvoice("SENT", 3);
        assertThat(delivery()).containsEntry("receipt_id", "r-1");
    }

    @Test
    void refusesToReconcileInADifferentMode() throws Exception {
        answer(noResponse(), noResponse(), noResponse());
        expect(Provider.SUCCESS, "FAILED", 3);
        when(gateway.mode()).thenReturn("LOCAL");
        answer();
        send(Provider.SUCCESS).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Envío pendiente de conciliar con SUCCESS en modo HTTP"));
        assertInvoice("FAILED", 3);
        assertThat(delivery()).containsEntry("gateway", "HTTP").containsEntry("status", "ACTIVE");
        when(gateway.mode()).thenReturn("HTTP");
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 4);
    }

    @Test
    void leavesJobsOfAnotherModeInTheQueue() throws Exception {
        answer();
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        when(gateway.mode()).thenReturn("LOCAL");
        var queued = state();
        assertIdle();
        assertBusy("QUEUED", 0);
        assertThat(state()).isEqualTo(queued);
        when(gateway.mode()).thenReturn("HTTP");
        answer(accepted("r-1"));
        queue.finish();
        assertInvoice("SENT", 1);
    }

    @Test
    void reusesTheKeyOfAFailedDeliveryAndAllowsAnotherModeAndProvider() throws Exception {
        answer(rejected());
        expect(Provider.SUCCESS, "FAILED", 1);
        answer(unavailable(), unavailable(), unavailable());
        expect(Provider.RECOVER, "FAILED", 4);
        when(gateway.mode()).thenReturn("LOCAL");
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 5);

        var first = calls.getFirst();
        var other = calls.get(1);
        var last = calls.getLast();
        assertThat(last).isEqualTo(first);
        assertThat(other.key()).isNotEqualTo(first.key());
        assertThat(other.invoiceReference()).isNotEqualTo(first.invoiceReference()).isNotEqualTo(other.key());
        assertThat(jdbc.queryForList("select provider || ' ' || gateway || ' ' || status from delivery "
                + "where invoice_id = ? order by id", String.class, id))
                .containsExactly("SUCCESS LOCAL SENT", "RECOVER HTTP FAILED");
    }

    @Test
    void sendsToAnotherProviderAfterThreeClearFailures() throws Exception {
        answer(unavailable(), unavailable(), unavailable());
        expect(Provider.FAIL, "FAILED", 3);
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 4);
        assertThat(actions()).containsExactly("QUEUE_FAIL", "SEND_FAIL_FAILED", "SEND_FAIL_FAILED", "SEND_FAIL_FAILED",
                "QUEUE_SUCCESS", "SEND_SUCCESS_SENT");
    }

    @Test
    void savesNothingWhenTheRequestCannotBeAudited() throws Exception {
        answer(rejected());
        assertRequestIsRolledBack();
        assertThat(deliveries()).isEmpty();
        assertThat(turns()).isEmpty();
        expect(Provider.SUCCESS, "FAILED", 1);
        // Tampoco debe alterar una entrega anterior.
        assertRequestIsRolledBack();
        assertIdle();
    }

    private void assertRequestIsRolledBack() throws Exception {
        var before = state();
        jdbc.execute("alter table operation add constraint reject_queue check "
                + "(resource_id <> " + id + " or action <> 'QUEUE_SUCCESS') nocheck");
        try {
            send(Provider.SUCCESS).andExpect(status().isConflict()).andExpect(header().doesNotExist("Location"));
        } finally {
            jdbc.execute("alter table operation drop constraint reject_queue");
        }
        assertThat(state()).isEqualTo(before);
    }

    /** Una entrega que la versión síncrona dejó a medias no se encola sola. Al repetir el envío conserva su clave. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void takesOverADeliveryInterruptedInTheSynchronousVersion(boolean uncertain) throws Exception {
        var key = UUID.randomUUID();
        jdbc.update("""
                insert into delivery(invoice_id, active_invoice_id, provider, gateway, idempotency_key, invoice_reference,
                                     status, uncertain, reservation, lease_until, created_at)
                values (?, ?, 'SUCCESS', 'HTTP', ?, ?, 'ACTIVE', ?, 1, ?, ?)
                """, id, id, key, UUID.randomUUID(), uncertain, now().plus(LEASE), now());
        assertBusy("PENDING", 0);
        queue.advance(LEASE);
        assertIdle();
        for (var other : List.of(Provider.FAIL, Provider.RECOVER)) {
            send(other).andExpect(status().isConflict()).andExpect(jsonPath("$.detail")
                    .value("Envío pendiente de conciliar con SUCCESS en modo HTTP"));
        }

        answer(rejected());
        send(Provider.SUCCESS).andExpect(status().isAccepted());
        assertThat(delivery()).containsEntry("uncertain", true).containsEntry("idempotency_key", key);
        queue.finish();
        assertInvoice("FAILED", 1);
        assertPending(Provider.SUCCESS);
        answer(accepted("r-1"));
        expect(Provider.SUCCESS, "SENT", 2);
        assertThat(calls).extracting(DeliveryRequest::key).containsOnly(key);
    }

    @Test
    void rejectsUrlsAsProviderWithoutReservingTheInvoice() throws Exception {
        answer();
        for (String input : List.of("\"http://127.0.0.1:9/deliveries\"", "\"\"", "null")) {
            mvc.perform(post("/api/invoices/{id}/send", id).header(AUTHORIZATION, accounts.admin())
                    .contentType(APPLICATION_JSON).content("{\"provider\":" + input + "}")).andExpect(status().isBadRequest());
        }
        assertInvoice("PENDING", 0);
        assertThat(deliveries()).isEmpty();
    }

    /** Una entrega sin conciliar rechaza otros proveedores sin llamarlos ni alterar los registros. */
    private void assertPending(Provider provider) throws Exception {
        assertThat(delivery()).containsEntry("status", "ACTIVE").containsEntry("uncertain", true)
                .containsEntry("lease_until", null).containsEntry("next_run_at", null).containsEntry("receipt_id", null);
        var before = state();
        answer();
        for (var other : Provider.values()) {
            if (other != provider) {
                send(other).andExpect(status().isConflict()).andExpect(jsonPath("$.detail")
                        .value("Envío pendiente de conciliar con " + provider + " en modo HTTP"));
            }
        }
        assertThat(state()).isEqualTo(before);
    }

    /** Un trabajo activo rechaza cualquier envío sin alterar su plazo, su reserva ni la auditoría. */
    private void assertBusy(String status, int attempts) throws Exception {
        assertInvoice(status, attempts);
        var before = state();
        for (var provider : Provider.values()) {
            send(provider).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("Envío en curso"));
        }
        assertThat(state()).isEqualTo(before);
    }

    /** El intento siguiente no empieza justo antes de cumplirse la espera y sí al cumplirse. */
    private void assertWaits(Duration delay) {
        assertThat(delivery()).containsEntry("next_run_at", now().plus(delay)).containsEntry("lease_until", null);
        queue.advance(delay.minus(TICK));
        assertThat(queue.run(Provider.FAIL)).isFalse();
        queue.advance(TICK);
        assertThat(queue.run(Provider.FAIL)).isTrue();
    }

    /** No queda ningún intento por ejecutar, por mucho tiempo que pase. */
    private void assertIdle() {
        queue.advance(Duration.ofDays(1));
        for (var provider : Provider.values()) {
            assertThat(queue.run(provider)).isFalse();
        }
    }

    /** El trabajador que perdió la reserva termina sin alterar lo que registró el otro. */
    private void assertLateResultIsIgnored() {
        assertThat(queue.run(Provider.SUCCESS)).isTrue();
        assertThat(state()).isEqualTo(takeover);
    }

    private interface Attempt {
        DeliveryResult run() throws Exception;
    }

    private void provide(Attempt attempt) {
        doAnswer(call -> {
            calls.add(call.getArgument(0));
            try {
                return attempt.run();
            } catch (Throwable ex) {
                failure = ex;
                throw ex;
            }
        }).when(gateway).deliver(any());
    }

    /** Prepara los resultados de los próximos intentos. Cualquier otra llamada hace fallar la prueba. */
    private void answer(DeliveryResult... results) {
        var pending = new ArrayList<>(Arrays.asList(results));
        provide(() -> {
            assertThat(pending).as("llamadas previstas al proveedor").isNotEmpty();
            return pending.removeFirst();
        });
    }

    /** Ejecuta otras acciones, en su propio hilo, mientras un trabajador espera al proveedor. */
    private void during(Attempt action) {
        provide(() -> {
            var result = CompletableFuture.supplyAsync(() -> {
                try {
                    return action.run();
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }).get(20, TimeUnit.SECONDS);
            takeover = state();
            return result;
        });
    }

    private ResultActions send(Provider provider) throws Exception {
        return mvc.perform(post("/api/invoices/{id}/send", id).header(AUTHORIZATION, accounts.admin())
                .contentType(APPLICATION_JSON).content("{\"provider\":\"" + provider + "\"}"));
    }

    /** Solicita un envío y ejecuta sus intentos hasta el estado final. */
    private void expect(Provider provider, String status, int attempts) throws Exception {
        send(provider).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
        queue.finish();
        assertInvoice(status, attempts);
    }

    private void assertInvoice(String status, int attempts) {
        assertThat(invoice()).containsEntry("status", status).containsEntry("attempts", attempts);
    }

    private Map<String, Object> invoice() {
        return jdbc.queryForMap("select status, attempts from invoice where id = ?", id);
    }

    private Map<String, Object> delivery() {
        return jdbc.queryForMap("select * from delivery where invoice_id = ?", id);
    }

    private List<Map<String, Object>> deliveries() {
        return jdbc.queryForList("select * from delivery where invoice_id = ? order by id", id);
    }

    private List<String> actions() {
        return jdbc.queryForList("select action from operation where resource_id = ? and company_id = ? "
                + "and action not like 'CREATE%' order by id", String.class, id, company);
    }

    private List<Object> state() {
        return List.of(invoice(), deliveries(), actions(), turns());
    }

    private List<Map<String, Object>> turns() {
        return jdbc.queryForList("select provider, last_turn from delivery_turn where company_id = ? order by provider", company);
    }

    private OffsetDateTime now() {
        return queue.now().atOffset(ZoneOffset.UTC);
    }

    private long create(String url, String json) throws Exception {
        var response = mvc.perform(post(url).header(AUTHORIZATION, accounts.admin())
                        .contentType(APPLICATION_JSON).content(json))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).get("id").asLong();
    }
}
