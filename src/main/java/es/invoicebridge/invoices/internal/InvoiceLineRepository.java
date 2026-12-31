package es.invoicebridge.invoices.internal;

import java.util.List;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class InvoiceLineRepository {
    private final JdbcTemplate jdbc;

    InvoiceLineRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void save(long invoiceId, List<InvoiceCalculator.Line> lines) {
        var rows = IntStream.range(0, lines.size()).mapToObj(index -> {
            var input = lines.get(index).input();
            var amounts = lines.get(index).amounts();
            return new Object[]{invoiceId, index + 1, input.description(), input.quantity(), input.unitPrice(),
                    input.taxPercent(), input.discountPercent(), amounts.gross(), amounts.discount(),
                    amounts.net(), amounts.tax(), amounts.amount()};
        }).toList();
        jdbc.batchUpdate("""
                insert into invoice_line (invoice_id, position, description, quantity, unit_price,
                    tax_percent, discount_percent, gross, discount, net, tax, amount)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
    }

    List<InvoiceCalculator.Line> findOrdered(long invoiceId) {
        return jdbc.query("""
                select description, quantity, unit_price, tax_percent, discount_percent, gross, discount, net, tax, amount
                from invoice_line where invoice_id = ? order by position
                """, (rs, row) -> new InvoiceCalculator.Line(
                new InvoiceLineInput(rs.getString("description"), rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("unit_price"), rs.getBigDecimal("tax_percent"), rs.getBigDecimal("discount_percent")),
                new InvoiceCalculator.Amounts(rs.getBigDecimal("gross"), rs.getBigDecimal("discount"),
                        rs.getBigDecimal("net"), rs.getBigDecimal("tax"), rs.getBigDecimal("amount"))), invoiceId);
    }
}
