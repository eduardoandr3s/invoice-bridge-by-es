package es.invoicebridge.invoices.internal;

import es.invoicebridge.integrations.api.Provider;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Turnos de las empresas en la cola de cada proveedor. Va primero la que lleva más tiempo sin recibir uno. */
@Repository
class DeliveryTurnRepository {
    private final JdbcTemplate jdbc;

    DeliveryTurnRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Turn(Provider provider, long companyId, long lastTurn) {}

    /** Empresas con algún trabajo vencido, por orden de turno. No bloquea ninguna fila. */
    List<Turn> findWaiting(Provider provider, String gateway, Instant now, int limit) {
        var time = now.atOffset(ZoneOffset.UTC);
        return jdbc.query("""
                select t.company_id, t.last_turn from delivery_turn t
                where t.provider = ? and exists (
                    select 1 from delivery d
                    where d.provider = t.provider and d.company_id = t.company_id and d.gateway = ?
                      and d.next_run_at <= ? and (d.lease_until is null or d.lease_until <= ?))
                order by t.last_turn, t.company_id
                fetch first ? rows only
                """, (rs, row) -> new Turn(provider, rs.getLong("company_id"), rs.getLong("last_turn")),
                provider.name(), gateway, time, time, limit);
    }

    /** Bloquea el turno sin esperar. Devuelve false si otro trabajador lo tiene o ya lo ha movido. */
    boolean tryLock(Turn turn) {
        return !jdbc.queryForList("""
                select company_id from delivery_turn
                where provider = ? and company_id = ? and last_turn = ? for update skip locked
                """, Long.class, turn.provider().name(), turn.companyId(), turn.lastTurn()).isEmpty();
    }

    /** Pasa la empresa al final. Si otro trabajador tiene bloqueado el turno, lo moverá él. */
    void advance(Provider provider, long companyId) {
        var free = jdbc.queryForList("""
                select company_id from delivery_turn where provider = ? and company_id = ? for update skip locked
                """, Long.class, provider.name(), companyId);
        if (!free.isEmpty()) {
            jdbc.update("""
                    update delivery_turn
                    set last_turn = 1 + (select max(last_turn) from delivery_turn where provider = ?)
                    where provider = ? and company_id = ?
                    """, provider.name(), provider.name(), companyId);
        }
    }

    /** Comprueba antes si existe, porque la inserción esperaría a quien estuviera moviendo ese turno. */
    void create(Provider provider, long companyId) {
        jdbc.update("""
                insert into delivery_turn(provider, company_id)
                select cast(? as varchar(20)), cast(? as bigint)
                where not exists (select 1 from delivery_turn where provider = ? and company_id = ?)
                on conflict do nothing
                """, provider.name(), companyId, provider.name(), companyId);
    }

    /** Crea los turnos de los trabajos que programó una versión sin reparto. */
    void createMissing() {
        jdbc.update("""
                insert into delivery_turn(provider, company_id)
                select distinct d.provider, d.company_id from delivery d
                where d.next_run_at is not null and not exists (
                    select 1 from delivery_turn t where t.provider = d.provider and t.company_id = d.company_id)
                order by d.provider, d.company_id
                on conflict do nothing
                """);
    }
}
