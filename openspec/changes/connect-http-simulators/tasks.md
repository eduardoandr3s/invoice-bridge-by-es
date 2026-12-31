# Tasks

## 1. Contrato y simulación

- [x] 1.1 Definir DTO, respuesta tipada, tabla de entregas y reglas de reserva y recuperación.
- [x] 1.2 Construir simulador con persistencia de recibos y tres instancias aisladas en Compose.

## 2. Adaptación

- [x] 2.1 Implementar gateway HTTP configurable, límites, credenciales independientes y redacción de logs.
- [x] 2.2 Separar reserva, llamada y confirmación con auditoría y exclusión de envíos concurrentes.
- [x] 2.3 Actualizar ArchUnit, adaptador local, ejemplos y guía de arranque y recuperación.

## 3. Verificación

- [x] 3.1 QA debe simular 4xx, 5xx, timeout, 429, reinicio, caída de un servicio y pérdida de respuesta tras aceptación.
- [x] 3.2 Seguridad debe verificar destinos cerrados, redirecciones, tamaño y ausencia de JWT y datos de cliente en tráfico y logs.
- [x] 3.3 Ejecutar ./mvnw verify y ./scripts/smoke.sh en modo HTTP comprobando recibos y recuentos.

## Resultado de la verificación

Con Java 21, `./mvnw verify` superó 157 pruebas de Surefire y 15 de Failsafe. Las de integración usan PostgreSQL 17 y la imagen real del simulador. `./scripts/smoke.sh` se ejecutó en modo HTTP y comprobó que los recibos de cada simulador coinciden con los confirmados por la API, la caída de FAIL, el reinicio de SUCCESS y la conciliación con la clave original.

QA encontró que un JSON con mucho anidamiento detenía el simulador en Alpine. Se limitó el cuerpo a 4 KiB. Seguridad no encontró defectos críticos ni altos. A raíz de su revisión, un 409 del proveedor queda pendiente de conciliar, se rechazan los puertos no válidos, cada proveedor tiene su propia red y el simulador no registra texto del cliente.

La caída del proceso se simula con excepciones y con la caducidad de la reserva, sin detener la aplicación. No se probó una entrega correcta por TLS. SECURITY.md recoge los riesgos pendientes, entre ellos el hilo retenido durante el envío.
