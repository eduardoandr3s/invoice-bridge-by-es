# Tasks

## 1. Modelo

- [x] 1.1 Fijar DTO, límites, redondeo y ejemplos en pruebas unitarias.
- [x] 1.2 Crear migración aditiva para invoice_line y verificar actualización desde V1 con datos.

## 2. Implementación

- [x] 2.1 Implementar calculadora de dominio y validación de los dos modos de entrada.
- [x] 2.2 Persistir cabecera, líneas y auditoría en una transacción y exponer el detalle ordenado.
- [x] 2.3 Actualizar contratos JSON y ejemplos sin cambiar el resumen de listados.

## 3. Verificación

- [x] 3.1 QA debe cubrir porcentajes, fracciones, límites, duplicados por empresa, históricos y rollback.
- [x] 3.2 Seguridad debe comprobar acceso a líneas de otra empresa, importes manipulados y límites de carga.
- [x] 3.3 Ejecutar ./mvnw verify y ./scripts/smoke.sh sobre PostgreSQL.

## Resultado de la verificación

Con Java 21, `./mvnw verify` superó 32 pruebas de Surefire y 6 de Failsafe sin omisiones. PostgreSQL 17 verificó la actualización desde V1 sin añadir líneas a las facturas históricas y la reversión de la transacción ante fallos en la segunda línea o en la auditoría.

QA comprobó el redondeo, los límites, la numeración y los contratos de resumen y detalle. Seguridad revisó el aislamiento por empresa, los importes manipulados y la carga. Los riesgos pendientes se documentan en SECURITY.md.

`./scripts/smoke.sh` comprobó con Keycloak y PostgreSQL el alta y la lectura de dos líneas por 21,78 y 0,06 EUR, con total de 21,84 EUR. Dos envíos concurrentes de una factura por importe directo produjeron un solo intento persistido.
