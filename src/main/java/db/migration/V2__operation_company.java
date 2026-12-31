package db.migration;

import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.LoggerFactory;

public class V2__operation_company extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws SQLException {
        var connection = context.getConnection();
        try (var sql = connection.createStatement()) {
            sql.execute("alter table operation add column company_id bigint references company(id)");
            sql.executeUpdate("""
                    update operation set company_id = case
                      when action = 'CREATE_COMPANY' then (select id from company where id = operation.resource_id)
                      when action = 'CREATE_CUSTOMER' then (select company_id from customer where id = operation.resource_id)
                      when action in ('CREATE_INVOICE', 'SEND_SUCCESS_SENT', 'SEND_RECOVER_FAILED',
                                      'SEND_RECOVER_SENT', 'SEND_FAIL_FAILED')
                        then (select company_id from invoice where id = operation.resource_id)
                    end
                    """);
            sql.execute("create index operation_company_idx on operation(company_id)");
            try (var rows = sql.executeQuery("select count(*) from operation where company_id is null")) {
                rows.next();
                LoggerFactory.getLogger(getClass()).info("Operaciones históricas sin empresa: {}", rows.getLong(1));
            }
            // PostgreSQL conserva las filas históricas y comprueba todas las escrituras posteriores.
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                sql.execute("alter table operation add constraint operation_company_required check (company_id is not null) not valid");
            }
        }
    }
}
