package es.invoicebridge;

import java.math.BigDecimal;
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

    private long customer(JdbcTemplate jdbc, long company) {
        return jdbc.queryForObject("""
                insert into customer(company_id, name, email) values (?, 'Demo', 'demo@example.org') returning id
                """, Long.class, company);
    }
}
