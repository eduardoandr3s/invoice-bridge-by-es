# Proposal

## Why

El alta actual solo almacena amount. Un integrador no puede comprobar cómo se ha calculado el importe ni consultar su desglose.

## What Changes

- Aceptar líneas ordenadas y calcular importes exclusivamente en el servidor.
- Mantener el alta por importe para clientes existentes y conservar los datos históricos.
- Mostrar el desglose de las facturas nuevas con líneas en el detalle.

## Capabilities

### New Capabilities

- `invoice-lines` — Calcular y conservar importes de factura en EUR a partir de líneas con impuestos y descuentos.

### Modified Capabilities

Se mantienen los contratos de `billing` y `company-access` para importes directos, permisos y numeración.

## Impact

Afecta a invoices, DTO de detalle, Flyway y pruebas de contrato. No requiere cambiar proveedores, estados ni la numeración única por empresa.
