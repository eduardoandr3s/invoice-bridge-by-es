package es.invoicebridge.invoices.internal;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;

record InvoiceLineInput(
        @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String description,
        @NotNull @Positive @Digits(integer = 6, fraction = 3) BigDecimal quantity,
        @NotNull @PositiveOrZero @Digits(integer = 12, fraction = 2) BigDecimal unitPrice,
        @NotNull @PositiveOrZero @Max(100) @Digits(integer = 3, fraction = 2) BigDecimal taxPercent,
        @PositiveOrZero @Max(100) @Digits(integer = 3, fraction = 2) BigDecimal discountPercent) {

    InvoiceLineInput {
        if (description != null) description = description.strip();
        if (discountPercent == null) discountPercent = BigDecimal.ZERO;
    }

    // Acotar también los exponentes antes de multiplicar o cambiar de escala.
    @JsonIgnore
    @AssertTrue
    public boolean isScaleBounded() {
        return (quantity == null || quantity.scale() >= -5)
                && (unitPrice == null || unitPrice.scale() >= -11)
                && (taxPercent == null || taxPercent.scale() >= -2)
                && discountPercent.scale() >= -2;
    }

    @JsonAnySetter
    void rejectExtra(String name, Object value) {
        throw new IllegalArgumentException("Campo de línea no permitido");
    }
}
