package es.invoicebridge;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MigrationIT extends PostgresTestSupport {
    @Test
    void upgradesPopulatedV1WithOverlappingResourceIds() {
        var source = new DriverManagerDataSource(database.getJdbcUrl(),
                database.getUsername(), database.getPassword());
        Flyway.configure().dataSource(source).target("1").load().migrate();
        var jdbc = new JdbcTemplate(source);
        long north = jdbc.queryForObject("insert into company(name) values ('North') returning id", Long.class);
        long south = jdbc.queryForObject("insert into company(name) values ('South') returning id", Long.class);
        long first = customer(jdbc, north);
        long second = customer(jdbc, south);
        long invoice = jdbc.queryForObject("""
                insert into invoice(company_id, customer_id, number, amount, status, attempts, created_at)
                values (?, ?, 'LEGACY', 42.75, 'SENT', 1, now()) returning id
                """, Long.class, south, second);
        assertThat(invoice).isEqualTo(first);
        jdbc.update("""
                insert into operation(created_at, actor, action, resource_id)
                values (now(), 'legacy', 'CREATE_CUSTOMER', ?), (now(), 'legacy', 'SEND_SUCCESS_SENT', ?),
                       (now(), 'legacy', 'CREATE_INVOICE', ?), (now(), 'legacy', 'CREATE_COMPANY', ?),
                       (now(), 'legacy', 'UNKNOWN', ?), (now(), 'legacy', 'CREATE_CUSTOMER', 9999)
                """, first, invoice, invoice, north, invoice);

        var latest = Flyway.configure().dataSource(source).load();
        latest.migrate();
        latest.validate();
        assertThat(latest.info().pending()).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from invoice_line", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from delivery", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select company_id from customer where id = ?", Long.class, first))
                .isEqualTo(north);
        assertThat(jdbc.queryForMap("""
                select i.amount, i.customer_id, c.company_id, i.attempts, i.status
                from invoice i join customer c on c.id=i.customer_id and c.company_id=i.company_id
                where i.id=? and i.number='LEGACY'
                """, invoice))
                .containsEntry("amount", new BigDecimal("42.75")).containsEntry("customer_id", second)
                .containsEntry("company_id", south).containsEntry("attempts", 1).containsEntry("status", "SENT");
        assertThat(jdbc.queryForList("""
                select company_id from operation where actor='legacy' order by id
                """, Long.class)).containsExactly(north, south, south, north, null, null);
        assertThat(jdbc.queryForList("""
                select action from operation where company_id is null order by id
                """, String.class)).containsExactly("UNKNOWN", "CREATE_CUSTOMER");
        assertThatThrownBy(() -> jdbc.update("""
                insert into operation(created_at, actor, action, resource_id)
                values (now(), 'new', 'CREATE_COMPANY', ?)
                """, north)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void addsDeliveriesToPopulatedV3AndEnforcesTheirState() {
        var source = new DriverManagerDataSource(database.getJdbcUrl() + "&currentSchema=v3",
                database.getUsername(), database.getPassword());
        var flyway = Flyway.configure().dataSource(source).schemas("v3");
        flyway.target("3").load().migrate();
        var jdbc = new JdbcTemplate(source);
        long company = jdbc.queryForObject("insert into company(name) values ('V3') returning id", Long.class);
        long customer = customer(jdbc, company);
        var invoices = Stream.of("SENT", "FAILED", "PENDING").map(status -> jdbc.queryForObject("""
                insert into invoice(company_id, customer_id, number, amount, status, attempts, created_at)
                values (?, ?, ?, 12.10, ?, 3, now()) returning id
                """, Long.class, company, customer, status, status)).toList();
        jdbc.update("""
                insert into invoice_line(invoice_id, position, description, quantity, unit_price, tax_percent,
                                         discount_percent, gross, discount, net, tax, amount)
                values (?, 1, 'Servicio', 1, 10, 21, 0, 10, 0, 10, 2.10, 12.10)
                """, invoices.getFirst());
        jdbc.update("""
                insert into operation(created_at, actor, action, resource_id, company_id)
                values (now(), 'v3', 'SEND_FAIL_FAILED', ?, ?)
                """, invoices.get(1), company);
        var tables = List.of("company", "customer", "invoice", "invoice_line", "operation");
        var before = tables.stream().map(table -> jdbc.queryForList("select * from " + table + " order by 1")).toList();

        var latest = flyway.target("latest").load();
        latest.migrate();
        latest.validate();
        assertThat(latest.info().pending()).isEmpty();
        assertThat(tables.stream().map(table -> jdbc.queryForList("select * from " + table + " order by 1")).toList())
                .isEqualTo(before);
        // Los envíos anteriores no tienen clave ni recibo que conciliar.
        assertThat(jdbc.queryForObject("select count(*) from delivery", Long.class)).isZero();

        long failed = invoices.get(1);
        long pending = invoices.getLast();
        insert(jdbc, failed, failed, "SUCCESS", "ACTIVE", null);
        insert(jdbc, failed, null, "FAIL", "FAILED", null);
        insert(jdbc, pending, null, "SUCCESS", "SENT", "r-1");
        rejects(jdbc, failed, failed, "RECOVER", "ACTIVE", null);
        rejects(jdbc, failed, null, "FAIL", "FAILED", null);
        rejects(jdbc, pending, null, "RECOVER", "ACTIVE", null);
        rejects(jdbc, pending, pending, "RECOVER", "FAILED", null);
        rejects(jdbc, pending, invoices.getFirst(), "RECOVER", "ACTIVE", null);
        rejects(jdbc, pending, null, "RECOVER", "SENT", null);
        rejects(jdbc, pending, null, "RECOVER", "FAILED", "r-2");
        rejects(jdbc, pending, null, "RECOVER", "UNKNOWN", null);
        rejects(jdbc, Long.MAX_VALUE, null, "RECOVER", "FAILED", null);
        assertThatThrownBy(() -> jdbc.update("update delivery set lease_until=now() where status='FAILED'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update delivery set idempotency_key=(select min(idempotency_key::text)::uuid from delivery)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("select count(*) from delivery", Long.class)).isEqualTo(3L);
    }

    private static void rejects(JdbcTemplate jdbc, long invoice, Long active, String provider, String status, String receipt) {
        assertThatThrownBy(() -> insert(jdbc, invoice, active, provider, status, receipt))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static void insert(JdbcTemplate jdbc, long invoice, Long active, String provider, String status, String receipt) {
        jdbc.update("""
                insert into delivery(invoice_id, active_invoice_id, provider, gateway, idempotency_key, invoice_reference,
                                     status, uncertain, reservation, receipt_id, created_at)
                values (?, ?, ?, 'HTTP', gen_random_uuid(), gen_random_uuid(), ?, false, 1, ?, now())
                """, invoice, active, provider, status, receipt);
    }

    private long customer(JdbcTemplate jdbc, long company) {
        return jdbc.queryForObject("""
                insert into customer(company_id, name, email) values (?, 'Demo', 'demo@example.org') returning id
                """, Long.class, company);
    }
}
