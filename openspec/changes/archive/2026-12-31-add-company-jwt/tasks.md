# Tasks

## 1. Identidad y datos

- [x] 1.1 Definir claims, roles, emisor de desarrollo y obtención de tokens de prueba.
- [x] 1.2 Crear migración versionada, verificar claves coincidentes y contabilizar registros sin atribución.

## 2. Aplicación

- [x] 2.1 Reemplazar Basic y configurar el validador Bearer y el contrato de autorización en ArchUnit.
- [x] 2.2 Aplicar filtros y permisos a todas las rutas y propagar actor y empresa a OperationLog.
- [x] 2.3 Adaptar Compose, pruebas, smoke.sh, SECURITY.md y ejemplos de autenticación.

## 3. Verificación

- [x] 3.1 QA debe probar tokens firmados, dos empresas, roles cruzados, consultas, altas y envíos.
- [x] 3.2 Seguridad debe verificar 401, 403, 404, ausencia de datos ajenos y de tokens en logs.
- [x] 3.3 Ejecutar ./mvnw verify y ./scripts/smoke.sh con el emisor local.

## Resultado de la verificación

Con Java 21, `./mvnw verify` superó 24 pruebas de Surefire y 5 de Failsafe sin omisiones. La actualización desde V1 distinguió recursos con el mismo ID y contabilizó dos filas sintéticas sin empresa verificable. Un lector recibió 403 mientras otra conexión mantenía bloqueada la factura.

La prueba `./scripts/smoke.sh` utilizó Keycloak, PostgreSQL 17 y la API en Compose. La recuperación requirió dos intentos. Dos envíos simultáneos de otra factura devolvieron 200 y 409 con un solo intento persistido.

QA cubrió las firmas, los permisos por empresa y la suplantación. Seguridad revisó los límites de confianza y la exposición en registros. Tras desactivar los detalles de restricciones JDBC de Hibernate, no se detectaron JWT ni detalles de filas en los registros de verificación revisados. Los riesgos de la demo y los requisitos del emisor se documentan en SECURITY.md.
