# Proposal

## Why

Los envíos bloquean la petición mientras se realizan todos los intentos, hasta 12 s con los plazos predeterminados. Los reintentos son inmediatos, por lo que rara vez superan una caída breve del proveedor. Si el proceso se detiene, el envío queda pendiente hasta que alguien repite la solicitud.

## What Changes

- **BREAKING** POST /api/invoices/{id}/send devuelve 202 y Location tras confirmar la solicitud. El resultado se consulta en el detalle de la factura.
- La factura admite tres estados nuevos, QUEUED, PROCESSING y RETRY_WAIT.
- Procesar el envío desde una cola PostgreSQL con espera progresiva y recuperar reservas caducadas sin intervención.
- Reservar trabajadores por proveedor para que la caída de uno no retrase a los demás.
- Mantener el máximo de tres intentos por solicitud y el historial acumulado.

## Capabilities

### New Capabilities

- `delivery-queue` — Programar envíos duraderos y reintentos asíncronos con recuperación ante reinicios y consulta del estado.

### Modified Capabilities

- `billing` — El envío finaliza en segundo plano.
- `http-delivery` — El trabajador recupera las reservas caducadas y descarta las confirmaciones tardías sin que haya una petición esperando.

## Impact

Parte de `invoice-mvp` y `connect-http-simulators`, ambos archivados. Cambian invoices, el registro de operations, la persistencia (migración V5), Compose, smoke.sh, las pruebas, la guía y el contrato OpenAPI. Los clientes que leen el resultado en la respuesta del envío deben pasar a consultar la factura.
