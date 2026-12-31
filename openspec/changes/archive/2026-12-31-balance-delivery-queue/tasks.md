# Tasks

## 1. Persistencia

- [x] 1.1 Añadir la migración V6 con la tabla `delivery_turn` y el índice por empresa que sustituye al actual, compatible con H2 y con la versión anterior.

## 2. Reparto

- [x] 2.1 Crear el turno de la empresa al aceptar la solicitud, en la misma transacción.
- [x] 2.2 Reclamar en dos pasos, por orden de turno y después por plazo, y avanzar el turno sin esperar a otros trabajadores.
- [x] 2.3 Crear al arrancar, y de forma periódica, los turnos que falten para los trabajos programados.
- [x] 2.4 Actualizar la guía y sustituir en SECURITY.md el riesgo de reparto por los que queden.

## 3. Verificación

- [x] 3.1 QA debe probar cada escenario con un hilo y reloj controlado, y con varios hilos en PostgreSQL. Incluir solicitudes y reclamaciones simultáneas sin interbloqueo y la actualización desde V5 con trabajos en cola.
- [x] 3.2 Seguridad debe verificar que ninguna empresa puede adelantar su turno desde la API ni deducir la actividad de otras, y qué ocurre si falta la fila de un turno.
- [x] 3.3 Repetir en PostgreSQL la medida del diseño con la implementación real, para confirmar el coste de reclamar.
- [x] 3.4 Ejecutar ./mvnw verify y ./scripts/smoke.sh.

## Resultado de la verificación

- `./mvnw -B clean verify` con Java 21, 208 pruebas de Surefire y 45 de Failsafe sin fallos. `./scripts/smoke.sh` en modo HTTP, correcto.
- QA encontró que una empresa podía recibir varios intentos seguidos mientras otra reclamación estaba sin confirmar, y que un intento podía no gastar turno si dos hilos coincidían. Ambos casos están corregidos y tienen prueba. Las dos pruebas de concurrencia afectadas pasaron 150 repeticiones cada una.
- Seguridad no encontró forma de adelantar turnos ni de obtener más desde la API. Tras su revisión, las solicitudes no esperan a quien mueve un turno, los turnos no dependen de una secuencia y los que faltan se crean al arrancar y cada minuto.
- La medida con la implementación final está en el diseño.

Límites de las pruebas.

- La revisión de turnos se prueba al arrancar, no su repetición cada minuto.
- El ensayo de Compose usa una sola empresa. El reparto se prueba con MockMvc y con PostgreSQL.
