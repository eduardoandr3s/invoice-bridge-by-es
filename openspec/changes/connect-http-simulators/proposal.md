# Proposal

## Why

SimulatedGateway resuelve todos los intentos en memoria. El MVP no permite comprobar latencia, indisponibilidad ni pérdida de respuesta tras la aceptación de una factura.

## What Changes

- Ejecutar tres instancias independientes de un simulador HTTP con los alias SUCCESS, FAIL y RECOVER.
- Añadir adaptador HTTP seleccionable, límites de red e idempotencia persistente.
- Separar las transacciones de reserva y confirmación de la llamada de red.

## Capabilities

### New Capabilities

- `http-delivery` — Conectar InvoiceBridge con proveedores simulados en procesos independientes mediante un contrato HTTP idempotente.

### Modified Capabilities

Ninguna. Se mantienen los requisitos vigentes de `billing`, incluidos los tres intentos por solicitud y el nuevo envío tras un fallo. El contrato público solo amplía los motivos del 409 en el envío.

## Impact

Cambia DeliveryGateway, DeliveryService, el módulo integrations, la persistencia de envíos (migración V4), Compose, smoke.sh y la descripción del envío en OpenAPI. Mantener el proveedor en memoria para pruebas rápidas. Esta propuesta introduce la base reutilizable por queue-delivery-retries.
