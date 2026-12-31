package es.invoicebridge;

import es.invoicebridge.invoices.internal.QueueDriver;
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

    @Test
    void queuesDeliveriesOnlyWithConsistentDataAndKeepsThoseOfV4() {
        var source = new DriverManagerDataSource(database.getJdbcUrl() + "&currentSchema=v4",
                database.getUsername(), database.getPassword());
        var flyway = Flyway.configure().dataSource(source).schemas("v4");
        flyway.target("4").load().migrate();
        var jdbc = new JdbcTemplate(source);
        long company = jdbc.queryForObject("insert into company(name) values ('V4') returning id", Long.class);
        long other = jdbc.queryForObject("insert into company(name) values ('Otra') returning id", Long.class);
        long customer = customer(jdbc, company);
        var invoices = Stream.of("SENT", "FAILED", "PENDING").map(status -> jdbc.queryForObject("""
                insert into invoice(company_id, customer_id, number, amount, status, attempts, created_at)
                values (?, ?, ?, 12.10, ?, 1, now()) returning id
                """, Long.class, company, customer, status, status)).toList();
        long sent = invoices.getFirst();
        long failed = invoices.get(1);
        long interrupted = invoices.getLast();
        insert(jdbc, sent, null, "SUCCESS", "SENT", "r-1");
        insert(jdbc, failed, null, "FAIL", "FAILED", null);
        insert(jdbc, interrupted, interrupted, "SUCCESS", "ACTIVE", null);
        jdbc.update("update delivery set lease_until = now() + interval '30 seconds' where status = 'ACTIVE'");
        var before = jdbc.queryForList("select * from delivery order by id");
        var billed = jdbc.queryForList("select * from invoice order by id");

        var latest = flyway.target("latest").load();
        latest.migrate();
        latest.validate();
        assertThat(latest.info().pending()).isEmpty();
        assertThat(jdbc.queryForList("select * from invoice order by id")).isEqualTo(billed);
        var after = jdbc.queryForList("select * from delivery order by id");
        assertThat(after).allSatisfy(row -> assertThat(row).containsEntry("attempt", 0)
                .containsEntry("company_id", null).containsEntry("actor", null).containsEntry("next_run_at", null));
        after.forEach(row -> row.keySet().removeAll(List.of("attempt", "company_id", "actor", "next_run_at")));
        assertThat(after).isEqualTo(before);

        // Sin empresa, sin sujeto, sin ordinal o con la empresa de otra factura no se puede programar.
        rejectsJob(jdbc, interrupted, null, "admin", 1, "delivery_queue_check");
        rejectsJob(jdbc, interrupted, company, null, 1, "delivery_queue_check");
        rejectsJob(jdbc, interrupted, company, "admin", 0, "delivery_queue_check");
        rejectsJob(jdbc, interrupted, company, "admin", 4, "delivery_attempt_check");
        rejectsJob(jdbc, interrupted, company, "admin", -1, "delivery_attempt_check");
        rejectsJob(jdbc, interrupted, other, "admin", 1, "delivery_company_fk");
        rejectsJob(jdbc, sent, company, "admin", 1, "delivery_queue_check");
        rejectsJob(jdbc, failed, company, "admin", 1, "delivery_queue_check");
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertThat(schedule(jdbc, interrupted, company, "admin", attempt)).isEqualTo(1);
        }
        for (String invalid : List.of("company_id = null", "company_id = " + other, "actor = null", "attempt = 0",
                "status = 'FAILED', active_invoice_id = null")) {
            assertThatThrownBy(() -> jdbc.update("update delivery set " + invalid + " where invoice_id = ?", interrupted))
                    .as(invalid).isInstanceOf(DataIntegrityViolationException.class);
        }

        // Con la cola vacía, la versión anterior puede volver a escribir sin conocer las columnas nuevas.
        jdbc.update("update delivery set next_run_at = null where invoice_id = ?", interrupted);
        String reserve = "update delivery set status = 'ACTIVE', active_invoice_id = invoice_id, uncertain = false, "
                + "reservation = reservation + 1, lease_until = now() + interval '30 seconds' where invoice_id = ?";
        String close = "update delivery set status = ?, receipt_id = ?, active_invoice_id = null, lease_until = null "
                + "where invoice_id = ? and status = 'ACTIVE'";
        assertThat(jdbc.update(close, "SENT", "r-2", interrupted)).isEqualTo(1);
        assertThat(jdbc.update(reserve, failed)).isEqualTo(1);
        assertThat(jdbc.update(close, "FAILED", null, failed)).isEqualTo(1);
        insert(jdbc, failed, failed, "SUCCESS", "ACTIVE", null);
        assertThat(jdbc.queryForList("select status from delivery order by id", String.class))
                .containsExactly("SENT", "FAILED", "SENT", "ACTIVE");
    }

    @Test
    void givesATurnToTheJobsQueuedInV5WithoutChangingThem() {
        var source = new DriverManagerDataSource(database.getJdbcUrl() + "&currentSchema=v5",
                database.getUsername(), database.getPassword());
        var flyway = Flyway.configure().dataSource(source).schemas("v5");
        flyway.target("5").load().migrate();
        var jdbc = new JdbcTemplate(source);
        long north = jdbc.queryForObject("insert into company(name) values ('Norte') returning id", Long.class);
        long south = jdbc.queryForObject("insert into company(name) values ('Sur') returning id", Long.class);
        long idle = jdbc.queryForObject("insert into company(name) values ('Sin cola') returning id", Long.class);
        long queued = job(jdbc, north, "QUEUED", "SUCCESS", 1);
        long processing = job(jdbc, north, "PROCESSING", "RECOVER", 2);
        jdbc.update("update delivery set lease_until = now() + interval '30 seconds' where invoice_id = ?", processing);
        job(jdbc, south, "RETRY_WAIT", "FAIL", 3);
        long uncertain = job(jdbc, idle, "FAILED", "SUCCESS", 3);
        jdbc.update("update delivery set next_run_at = null, uncertain = true where invoice_id = ?", uncertain);
        var tables = List.of("company", "customer", "invoice", "delivery");
        var before = tables.stream().map(table -> jdbc.queryForList("select * from " + table + " order by id")).toList();

        var latest = flyway.target("latest").load();
        latest.migrate();
        latest.validate();
        assertThat(latest.info().pending()).isEmpty();
        assertThat(turns(jdbc)).isEmpty();
        QueueDriver.createMissingTurns(jdbc);
        assertThat(turns(jdbc)).containsExactly("FAIL " + south + " 0", "RECOVER " + north + " 0", "SUCCESS " + north + " 0");

        assertThat(tables.stream().map(table -> jdbc.queryForList("select * from " + table + " order by id")).toList())
                .isEqualTo(before);

        jdbc.update("update delivery_turn set last_turn = 7 where provider = 'SUCCESS'");
        // La versión anterior sigue pudiendo cerrar y aceptar trabajos sin conocer los turnos.
        jdbc.update("update delivery set status = 'SENT', receipt_id = 'r-1', active_invoice_id = null, next_run_at = null "
                + "where invoice_id = ?", queued);
        job(jdbc, north, "QUEUED", "SUCCESS", 1);
        job(jdbc, south, "QUEUED", "SUCCESS", 1);
        // Al actualizar otra vez solo se crea el turno que falta y se conservan los demás.
        for (int start = 0; start < 2; start++) {
            QueueDriver.createMissingTurns(jdbc);
            assertThat(turns(jdbc)).containsExactly("FAIL " + south + " 0", "RECOVER " + north + " 0",
                    "SUCCESS " + north + " 7", "SUCCESS " + south + " 0");
        }
        for (String invalid : List.of("('SUCCESS', " + north + ")", "('SUCCESS', 9999)", "(null, " + idle + ")", "('FAIL', null)")) {
            assertThatThrownBy(() -> jdbc.update("insert into delivery_turn(provider, company_id) values " + invalid))
                    .as(invalid).isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    private static List<String> turns(JdbcTemplate jdbc) {
        return jdbc.queryForList("select provider || ' ' || company_id || ' ' || last_turn from delivery_turn "
                + "order by provider, company_id", String.class);
    }

    /** Trabajo programado como lo escribe V5, con su factura. */
    private long job(JdbcTemplate jdbc, long company, String status, String provider, int attempt) {
        long invoice = jdbc.queryForObject("""
                insert into invoice(company_id, customer_id, number, amount, status, attempts, created_at)
                values (?, ?, gen_random_uuid()::text, 12.10, ?, ?, now()) returning id
                """, Long.class, company, customer(jdbc, company), status, attempt - 1);
        insert(jdbc, invoice, invoice, provider, "ACTIVE", null);
        assertThat(schedule(jdbc, invoice, company, "admin", attempt)).isEqualTo(1);
        return invoice;
    }

    private static void rejectsJob(JdbcTemplate jdbc, long invoice, Long company, String actor, int attempt, String constraint) {
        assertThatThrownBy(() -> schedule(jdbc, invoice, company, actor, attempt))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining(constraint);
    }

    private static int schedule(JdbcTemplate jdbc, long invoice, Long company, String actor, int attempt) {
        return jdbc.update("""
                update delivery set company_id = ?, actor = ?, attempt = ?, next_run_at = now(), lease_until = null
                where invoice_id = ?
                """, company, actor, attempt, invoice);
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
