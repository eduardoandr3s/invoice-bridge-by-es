# Tasks

## 1. Preparación

- [x] 1.1 Comprobar que `invoice-mvp` y `connect-http-simulators` están archivados y revisar el contrato de entrega vigente.
- [x] 1.2 Añadir la migración V5 con empresa, sujeto, ordinal, plazo, restricciones de consistencia e índice, compatible con las entregas de V4.

## 2. Ejecución

- [x] 2.1 Implementar la aceptación 202 con Location, exclusión de duplicados y auditoría atómica.
- [x] 2.2 Implementar los trabajadores por proveedor, el reloj, las reservas versionadas, los plazos y el tratamiento de errores.
- [x] 2.3 Actualizar el esquema de estados, OpenAPI, README, Compose, smoke.sh y las pruebas del envío síncrono.

## 3. Verificación

- [x] 3.1 QA debe probar con reloj controlado, dos trabajadores, transacciones confirmadas y caída tras aceptación HTTP.
- [x] 3.2 Seguridad debe verificar aislamiento, actor original, ausencia de JWT y rechazo de trabajos inconsistentes.
- [x] 3.3 Ejecutar ./mvnw verify y ./scripts/smoke.sh con sondeo acotado hasta estado terminal, incluida la caída real de la API durante un envío.

## Resultado de la verificación

- `./mvnw -B clean verify` con Java 21, 198 pruebas de Surefire y 29 de Failsafe sin fallos.
- `./scripts/smoke.sh` en modo HTTP. Incluye agotar los plazos con el proveedor en pausa y conciliar después, y terminar la API durante una llamada. Al arrancar de nuevo recupera el recibo sin intervención y registra un solo intento.
- QA repitió doce veces las pruebas de concurrencia en PostgreSQL sin fallos.
- Seguridad no encontró fallos de autorización, suplantación ni exposición del JWT. Tras su revisión, un `Error` del adaptador cuenta como intento incierto y el plazo de la reserva empieza al obtener los bloqueos.

Límites de las pruebas.

- La parada ordenada se comprueba con el trabajador y con el cierre del contexto, no con el proceso completo.
- La repetición de un envío síncrono interrumpido se prueba con la aplicación sobre H2. En PostgreSQL se prueban la migración desde V4 y sus restricciones.
- No hay pruebas de carga. `SECURITY.md` recoge los riesgos de reparto entre empresas y de recuperación sin límite.
