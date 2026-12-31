package es.invoicebridge.invoices.internal;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class InvoiceCalculator {
    private InvoiceCalculator() {}

    record Amounts(BigDecimal gross, BigDecimal discount, BigDecimal net, BigDecimal tax, BigDecimal amount) {
        Amounts {
            for (var value : List.of(gross, discount, net, tax, amount)) {
                if (value.precision() > 14) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Importe fuera de rango");
                }
            }
        }

        Amounts plus(Amounts other) {
            return new Amounts(gross.add(other.gross), discount.add(other.discount), net.add(other.net),
                    tax.add(other.tax), amount.add(other.amount));
        }
    }

    record Line(@JsonUnwrapped InvoiceLineInput input, @JsonUnwrapped Amounts amounts) {}
    record Breakdown(List<Line> lines, Amounts totals) {}

    static Breakdown calculate(List<InvoiceLineInput> inputs) {
        return summarize(inputs.stream().map(InvoiceCalculator::calculateLine).toList());
    }

    static Breakdown summarize(List<Line> lines) {
        var totals = lines.stream().map(Line::amounts).reduce(Amounts::plus).orElseThrow();
        if (totals.amount().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El total debe ser positivo");
        }
        return new Breakdown(lines, totals);
    }

    private static Line calculateLine(InvoiceLineInput input) {
        var gross = input.quantity().multiply(input.unitPrice()).setScale(2, RoundingMode.HALF_UP);
        var discount = percentage(gross, input.discountPercent());
        var net = gross.subtract(discount);
        var tax = percentage(net, input.taxPercent());
        return new Line(input, new Amounts(gross, discount, net, tax, net.add(tax)));
    }

    private static BigDecimal percentage(BigDecimal base, BigDecimal percent) {
        return base.multiply(percent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    }
}
