# Proposal

## Why

La suite principal usa H2 y la comprobación PostgreSQL depende de un script manual. Las diferencias de SQL, bloqueos y migraciones pueden llegar a main sin una prueba reproducible.

## What Changes

- Ejecutar pruebas de integración reales con PostgreSQL 17 y Flyway mediante Testcontainers.
- Separar pruebas rápidas y pruebas de integración en Maven.
- Ejecutar la verificación en pull requests y pushes a main, conservando informes de fallos.

## Capabilities

### New Capabilities

- `postgres-ci` — Verificar cada cambio con PostgreSQL efímero mediante Testcontainers y automatizar la comprobación en GitHub Actions.

### Modified Capabilities

Ninguna de las especificaciones publicadas. La referencia funcional es el cambio `invoice-mvp`.

## Impact

Afecta a pom.xml, src/test, Dockerfile, README y .github/workflows. Sin cambios en la API ni en la base de producción. Puede aplicarse primero para proteger las demás propuestas.
