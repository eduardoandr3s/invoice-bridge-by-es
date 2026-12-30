# Design

## Context

El Dockerfile ejecuta mvn package durante la construcción. El script smoke.sh ya verifica Compose y concurrencia. Las pruebas rápidas y ArchUnit deben seguir disponibles sin un motor Docker.

## Goals / Non-Goals

**Objetivo.** Comprobar el motor de producción y las migraciones desde una base nueva y una existente.

**Fuera de alcance.** Publicar imágenes, desplegar, modificar las reglas de protección de main o acceder a datos externos.

## Decisions

### Separación de fases

Mantener JUnit, Mockito, H2 y ArchUnit en Surefire durante test. Añadir dependencias de Testcontainers para PostgreSQL y JUnit en alcance test. Configurar Failsafe para *IT en integration-test y verify con failIfNoTests. El comando ./mvnw verify exige Docker. El empaquetado dentro de Docker sigue en package y no necesita montar el socket.

### Base aislada

Usar PostgreSQL 17 efímero con puertos asignados y credenciales generadas. Inyectar conexión dinámica al contexto y ejecutar las migraciones reales. Usar bases separadas para V1 con datos y para instalación limpia. Confirmar datos antes de probar conexiones concurrentes. Aislar fixtures entre casos y evitar depender de IDs fijos.

### GitHub Actions

Proponer runner Linux alojado, Temurin 21, Maven Wrapper y caché de dependencias del POM. Ejecutar ./mvnw -B verify con límite de tiempo y publicar informes saneados de Surefire y Failsafe incluso si hay fallo. Configurar contents: read, acciones fijadas por SHA completo, checkout sin credenciales persistentes y evento pull_request. Seguir la [guía de seguridad de GitHub Actions](https://docs.github.com/en/actions/reference/security/secure-use).

### Cobertura incremental

Partir de la numeración por empresa, rollback y doble envío actuales. Al aplicar JWT y líneas, ampliar escenarios V1. Al introducir la cola, adaptar el resultado esperado de 200/409 a 202/409 y verificar el estado final. Mantener smoke.sh para comprobar la imagen y la topología Compose por separado.

## Risks / Trade-offs

El arranque de contenedores aumenta la duración. Acotar tiempos, verificar disponibilidad de Docker y fallar si la suite no se ejecuta. Usar datos sintéticos, excluir secretos de artefactos y aislar contribuciones externas de runners persistentes.
