# Design

## Context

Invoice.amount está limitado a numeric(14,2) positivo. SecurityApiTest comprueba listas exactas de campos. El importe y la numeración deben seguir teniendo una sola fuente de verdad.

## Goals / Non-Goals

**Objetivo.** Obtener importes reproducibles y auditar los componentes de cada cálculo.

**Fuera de alcance.** Normativa fiscal específica, retenciones, descuentos globales, divisas, abonos y catálogo de productos.

## Decisions

### Entrada compatible

POST /api/invoices admite exactamente uno de amount o lines. Cada línea exige description de 1 a 200 caracteres tras recortar, quantity positiva con hasta 6 enteros y 3 decimales, unitPrice no negativo con hasta 12 enteros y 2 decimales, taxPercent obligatorio y discountPercent opcional con valor cero. Ambos porcentajes van de 0 a 100 con hasta dos decimales. Rechazar subtotales aportados por el cliente.

### Cálculo por línea

Usar BigDecimal y HALF_UP a céntimos en cada paso. Bruto = cantidad × precio. Descuento = bruto × porcentaje / 100. Base = bruto − descuento. Impuesto = base × porcentaje / 100. Total = base + impuesto. Sumar magnitudes redondeadas por línea. Cada importe debe caber en numeric(14,2) y el total de la factura debe ser positivo.

### Persistencia y lectura

Nueva migración para invoice_line con FK a invoice y posición única por factura. Guardar entradas y cantidades calculadas en la misma transacción del alta y su auditoría. El POST y la lista conservan el resumen actual. GET /api/invoices/{id} añade lines y totals solo para facturas desglosadas. totals incluye gross, discount, net, tax y amount. Consultar líneas únicamente tras autorizar la factura.

## Risks / Trade-offs

El redondeo por línea puede diferir del cálculo agregado. Fijar ejemplos en pruebas y documentación. Evitar inventar impuestos para históricos sin desglose y conservar V1.

### Contrato y límites de lectura

La migración V3 conserva V1 y V2. La posición interna empieza en 1. El detalle presenta cada línea en orden con los cinco campos de entrada y gross, discount, net, tax y amount. Se suman los importes persistidos sin recalcular el histórico. El alta conserva los campos del resumen y rechaza los importes derivados tanto en cabecera como en línea.

Se limita el cuerpo JSON del alta de factura a 256 KiB antes de deserializarlo, incluso sin Content-Length. El límite admite cien descripciones de 200 caracteres escapados. Una petición mayor devuelve 413. El control de empresa precede a la lectura de líneas.
