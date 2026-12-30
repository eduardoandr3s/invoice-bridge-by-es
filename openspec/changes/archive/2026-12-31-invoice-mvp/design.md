## Context

Proyecto de portfolio para un equipo con acceso compartido a todas las empresas.

## Goals / Non-Goals

Probar persistencia y recuperación de errores. Quedan fuera fiscalidad, cobros y aislamiento por empresa.

## Decisions

Usar Spring MVC y JPA con Flyway. La empresa se deriva del cliente y una restricción única protege la numeración concurrente. El envío simulado bloquea la factura en una transacción y guarda cada intento. Se permiten nuevos envíos tras un fallo.

## Risks / Trade-offs

Los intentos inmediatos sirven para el simulador. Antes de integrar una red real se necesitarán entrega asíncrona, espera progresiva e idempotencia externa.
