package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.DeliveryRequest;
import es.invoicebridge.integrations.api.DeliveryResult;
import es.invoicebridge.integrations.api.Provider;
import es.invoicebridge.operations.api.OperationLog;
import es.invoicebridge.security.api.CompanyAccess;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

/**
 * Transacciones breves de la cola. La solicitud bloquea la factura, solo escribe entregas sin programar y crea el
 * turno de la empresa. El trabajador solo espera por la factura de una entrega programada. No espera por turnos ni por
 * entregas. Así no pueden bloquearse entre sí.
 */
@Service
@EnableConfigurationProperties(DeliverySettings.class)
class DeliveryQueue {
    private static final Logger log = LoggerFactory.getLogger(DeliveryQueue.class);
    /** Empresas que se prueban por reclamación. Solo se pasa a la siguiente si otros están atendiendo a la anterior. */
    private static final int CANDIDATES = 50;

    private final CompanyAccess access;
    private final InvoiceRepository invoices;
    private final DeliveryRepository deliveries;
    private final DeliveryTurnRepository turns;
    private final OperationLog operations;
    private final DeliveryGateway gateway;
    private final DeliverySettings settings;
    private final Clock clock;

    DeliveryQueue(CompanyAccess access, InvoiceRepository invoices, DeliveryRepository deliveries,
                  DeliveryTurnRepository turns, OperationLog operations, DeliveryGateway gateway,
                  DeliverySettings settings, Clock clock) {
        if (settings.lease().compareTo(gateway.timeout()) <= 0) {
            throw new IllegalStateException("bridge.delivery.lease debe superar el plazo de un intento");
        }
        this.access = access;
        this.invoices = invoices;
        this.deliveries = deliveries;
        this.turns = turns;
        this.operations = operations;
        this.gateway = gateway;
        this.settings = settings;
        this.clock = clock;
    }

    record Reservation(long deliveryId, int version, DeliveryRequest request) {}

    @Transactional
    public InvoiceView enqueue(long id, Provider provider) {
        var invoice = invoices.findForSendingByIdAndCompanyIdIn(id, access.administered())
                .orElseThrow(() -> new ResponseStatusException(
                        invoices.existsByIdAndCompanyIdIn(id, access.companies()) ? FORBIDDEN : NOT_FOUND));
        if ("SENT".equals(invoice.status)) {
            throw new ResponseStatusException(CONFLICT, "Factura ya enviada");
        }
        var now = clock.instant();
        deliveries.findByActiveInvoiceId(id).ifPresent(active -> {
            // Una reserva sin programar procede de la versión síncrona y vence sola.
            if (active.isQueued() || active.isReserved(now)) {
                throw new ResponseStatusException(CONFLICT, "Envío en curso");
            }
            if (active.provider != provider || !active.gateway.equals(gateway.mode())) {
                throw new ResponseStatusException(CONFLICT, "Envío pendiente de conciliar con " + active.provider
                        + " en modo " + active.gateway);
            }
        });
        var delivery = deliveries.findByInvoiceIdAndProvider(id, provider)
                .orElseGet(() -> new Delivery(id, provider, now));
        delivery.enqueue(gateway.mode(), invoice.companyId, access.subject(), now);
        deliveries.save(delivery);
        turns.create(provider, invoice.companyId);
        invoice.status = "QUEUED";
        operations.record(invoice.companyId, "QUEUE_" + provider, id);
        return InvoiceView.from(invoice);
    }

    /** Permite que participen en el reparto los trabajos aceptados por una versión que no guardaba turnos. */
    @Transactional
    public void createMissingTurns() {
        turns.createMissing();
    }

    /** Reserva el intento más antiguo de la empresa a la que le toca. */
    @Transactional
    public Optional<Reservation> claim(Provider provider) {
        var now = clock.instant();
        var waiting = turns.findWaiting(provider, gateway.mode(), now, CANDIDATES);
        return waiting.stream().filter(turns::tryLock).flatMap(turn -> takeTurn(turn, now)).findFirst()
                // Solo se repite con una empresa que otros están atendiendo si ninguna más tiene trabajos libres.
                .or(() -> waiting.stream().flatMap(turn -> findDue(turn, now)).findFirst())
                .map(this::reserve);
    }

    private Stream<Delivery> takeTurn(DeliveryTurnRepository.Turn turn, Instant now) {
        var due = findDue(turn, now).toList();
        if (due.isEmpty()) {
            // Otro trabajador se llevó el trabajo sin poder mover el turno que este tiene bloqueado.
            turns.advance(turn.provider(), turn.companyId());
        }
        return due.stream();
    }

    private Stream<Delivery> findDue(DeliveryTurnRepository.Turn turn, Instant now) {
        return deliveries.findDue(turn.provider(), gateway.mode(), turn.companyId(), now, Limit.of(1)).stream();
    }

    /** Una reserva caducada se recupera con el mismo ordinal y clave. */
    private Reservation reserve(Delivery delivery) {
        var invoice = lockInvoice(delivery);
        turns.advance(delivery.provider, delivery.companyId);
        // El plazo empieza tras obtener los bloqueos.
        delivery.reserve(clock.instant().plus(settings.lease()));
        invoice.status = "PROCESSING";
        return new Reservation(delivery.id, delivery.reservation, new DeliveryRequest(delivery.provider, delivery.attempt,
                delivery.idempotencyKey, delivery.invoiceReference, invoice.number, invoice.amount));
    }

    /** Registra el intento si la reserva sigue siendo de quien lo ejecutó. */
    @Transactional
    public void record(Reservation reservation, DeliveryResult result) {
        var delivery = deliveries.findForRecordingById(reservation.deliveryId()).orElseThrow();
        if (!delivery.isHeldBy(reservation.version())) {
            log.warn("Entrega {}: se descarta {} porque otro trabajador recuperó la reserva",
                    reservation.deliveryId(), result.status());
            return;
        }
        var invoice = lockInvoice(delivery);
        invoice.attempts++;
        operations.record(invoice.companyId, delivery.actor, "SEND_" + delivery.provider + "_" + result.status(),
                invoice.id);
        delivery.uncertain |= result.status() == DeliveryResult.Status.UNCERTAIN;
        if (result.status() == DeliveryResult.Status.SENT) {
            delivery.accept(result.receiptId());
            invoice.status = "SENT";
        } else if (result.retryable() && delivery.attempt < DeliverySettings.MAX_ATTEMPTS) {
            delivery.retry(clock.instant().plus(settings.retryDelays().get(delivery.attempt - 1)));
            invoice.status = "RETRY_WAIT";
        } else {
            delivery.fail();
            invoice.status = "FAILED";
        }
    }

    private Invoice lockInvoice(Delivery delivery) {
        return invoices.findForDeliveryByIdAndCompanyId(delivery.invoiceId, delivery.companyId).orElseThrow();
    }
}
