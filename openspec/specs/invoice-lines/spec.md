# invoice-lines Specification

## Purpose
Calcular y conservar importes de factura en EUR a partir de líneas con impuestos y descuentos.

## Requirements

### Requirement: Datos de entrada
La API SHALL aceptar entre 1 y 100 líneas válidas como alternativa al importe directo.

#### Scenario: Modos incompatibles
- **WHEN** el cuerpo incluye amount y lines, omite ambos, aporta importes calculados o envía una lista vacía
- **THEN** se devuelve 400 sin persistir factura ni operaciones

#### Scenario: Límites
- **WHEN** hay 101 líneas, cantidad cero, precio negativo, un porcentaje fuera de rango o exceso de escala
- **THEN** se devuelve 400 sin escrituras parciales

### Requirement: Cálculo monetario
El servidor SHALL redondear cada paso por línea a dos decimales con HALF_UP y sumar los resultados.

#### Scenario: Descuento antes del impuesto
- **WHEN** se facturan dos unidades de 10,00 con descuento del 10 % e impuesto del 21 %
- **THEN** el bruto es 20,00, el descuento 2,00, la base 18,00, el impuesto 3,78 y amount 21,78

#### Scenario: Medio céntimo
- **WHEN** dos líneas de 0,05 cada una llevan un 10 % de impuesto y ningún descuento
- **THEN** cada impuesto es 0,01 y el total es 0,12

#### Scenario: Importe imposible
- **WHEN** el cálculo desborda la precisión o el total resulta cero
- **THEN** el alta responde 400 y no se almacena el documento

### Requirement: Compatibilidad y atomicidad
El detalle SHALL conservar el orden y los importes originales de las líneas y mantener legibles los documentos anteriores.

#### Scenario: Histórico
- **WHEN** se consulta una factura V1 o creada solo con amount
- **THEN** se conserva el JSON original sin líneas ni impuestos ficticios

#### Scenario: Error de persistencia
- **WHEN** falla la escritura de una línea o de la auditoría
- **THEN** se revierten cabecera, líneas y operación en conjunto

#### Scenario: Lectura autorizada
- **WHEN** un lector consulta una factura desglosada de su empresa
- **THEN** el detalle devuelve lines en el orden de entrada y totals, mientras el listado y el alta solo muestran el resumen

#### Scenario: Factura ajena
- **WHEN** un lector solicita el detalle de una factura de otra empresa
- **THEN** se devuelve 404 sin consultar ni revelar sus líneas

#### Scenario: Cuerpo excesivo
- **WHEN** el cuerpo del alta de factura supera 256 KiB
- **THEN** la API devuelve 413 antes de deserializarlo o guardar datos
