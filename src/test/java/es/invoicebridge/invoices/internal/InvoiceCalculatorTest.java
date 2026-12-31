package es.invoicebridge.invoices.internal;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InvoiceCalculatorTest {
    @Test
    void deductsDiscountBeforeComputingTax() {
        var line = new InvoiceLineInput("Servicio", new BigDecimal("2"), BigDecimal.TEN,
                new BigDecimal("21"), BigDecimal.TEN);
        var totals = InvoiceCalculator.calculate(List.of(line)).totals();
        assertThat(totals.gross()).isEqualByComparingTo("20.00");
        assertThat(totals.discount()).isEqualByComparingTo("2.00");
        assertThat(totals.net()).isEqualByComparingTo("18.00");
        assertThat(totals.tax()).isEqualByComparingTo("3.78");
        assertThat(totals.amount()).isEqualByComparingTo("21.78");
    }

    @Test
    void roundsEachHalfCentBeforeSumming() {
        var line = new InvoiceLineInput("Unidad", BigDecimal.ONE, new BigDecimal("0.05"),
                BigDecimal.TEN, BigDecimal.ZERO);
        var result = InvoiceCalculator.calculate(List.of(line, line));
        assertThat(result.lines()).hasSize(2).allSatisfy(item ->
                assertThat(item.amounts().tax()).isEqualByComparingTo("0.01"));
        assertThat(result.totals().tax()).isEqualByComparingTo("0.02");
        assertThat(result.totals().amount()).isEqualByComparingTo("0.12");
    }

    @Test
    void usesRoundedGrossForDiscountAndRoundedNetForTax() {
        var line = new InvoiceLineInput("Fracción", new BigDecimal("0.045"), BigDecimal.ONE,
                new BigDecimal("12.50"), BigDecimal.TEN);
        var totals = InvoiceCalculator.calculate(List.of(line)).totals();
        assertThat(totals.gross()).isEqualByComparingTo("0.05");
        assertThat(totals.discount()).isEqualByComparingTo("0.01");
        assertThat(totals.net()).isEqualByComparingTo("0.04");
        assertThat(totals.tax()).isEqualByComparingTo("0.01");
        assertThat(totals.amount()).isEqualByComparingTo("0.05");
    }
}
