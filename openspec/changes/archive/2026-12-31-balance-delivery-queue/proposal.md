# Proposal

## Why

La cola atiende los trabajos de cada proveedor por orden de llegada. Una empresa que acepta muchos envíos seguidos ocupa todos los turnos hasta terminarlos y retrasa a las demás. Con los valores predeterminados y un proveedor que agota los plazos, 60 envíos de una empresa suponen unos dos minutos de espera para la siguiente. `SECURITY.md` lo recoge como riesgo pendiente.

## What Changes

- Alternar los intentos de cada proveedor entre las empresas con trabajos vencidos, empezando por la que lleva más tiempo sin turno.
- Mantener el orden de llegada dentro de cada empresa.
- Contar los reintentos y las recuperaciones en el turno de su empresa.
- Guardar el último turno de cada empresa y proveedor en PostgreSQL, compartido por todas las instancias.

La API, los estados, los plazos y el límite de tres intentos no cambian.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `delivery-queue` — Añadir el reparto de turnos entre empresas.

## Impact

Parte de `queue-delivery-retries`, ya archivado. Cambian la reclamación de trabajos en invoices, la persistencia (migración V6), las pruebas, `SECURITY.md` y la guía. El contrato OpenAPI y Compose no cambian.
