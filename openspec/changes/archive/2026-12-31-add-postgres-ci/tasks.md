# Tasks

## 1. Maven y PostgreSQL

- [x] 1.1 Separar Surefire y Failsafe, fijar dependencias de prueba y mantener package sin Docker anidado.
- [x] 1.2 Preparar contenedores con conexión dinámica y datos sintéticos para base limpia y V1.
- [x] 1.3 QA debe implementar pruebas de migración, unicidad, rollback y concurrencia en transacciones distintas.

## 2. Automatización

- [x] 2.1 Crear workflow para pull_request y push a main con Java 21, Maven Wrapper, límites e informes.
- [x] 2.2 Seguridad debe revisar permisos mínimos, SHA de acciones, cachés, forks y artefactos.
- [x] 2.3 Documentar requisitos locales, comandos y diagnóstico de fallos en README.

## 3. Verificación

- [x] 3.1 Ejecutar ./mvnw test sin Docker, ./mvnw verify con Docker y ./scripts/smoke.sh.
- [x] 3.2 Comprobar fallo ante Docker ausente y suite vacía. Validar sintaxis del workflow y revisar su primera ejecución autorizada.

## Resultado local

Java 21 ejecutó 21 pruebas sin Docker y 5 adicionales con PostgreSQL 17 mediante Testcontainers. El ensayo de Compose confirmó un solo intento persistido ante dos peticiones concurrentes. Failsafe rechazó tanto la ausencia de Docker como una suite vacía. Se verificaron los tres SHA contra sus etiquetas y actionlint validó el workflow.

## Seguimiento de la tarea 3.2

La [primera ejecución de GitHub Actions](https://github.com/eduardoandr3s/invoice-bridge-by-es/actions/runs/52861395647) de `f04f53e` finalizó correctamente. El artefacto `resultados-1` confirma 21 pruebas de Surefire y 5 de Failsafe sin errores, fallos ni omisiones.
