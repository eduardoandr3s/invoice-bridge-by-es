# postgres-ci Specification

## Purpose
Verificar cada cambio con PostgreSQL efímero mediante Testcontainers y automatizar la comprobación en GitHub Actions.

## Requirements

### Requirement: Integración PostgreSQL
La verificación Maven SHALL iniciar PostgreSQL temporal y ejecutar Flyway y las pruebas de integración sin depender de una base instalada.

#### Scenario: Instalación limpia
- **WHEN** se ejecuta verify con Docker disponible
- **THEN** se validan las migraciones en una base vacía y se ejecutan pruebas contra PostgreSQL 17

#### Scenario: Actualización
- **WHEN** se migra una base V1 con empresas, clientes, facturas y operaciones con IDs coincidentes
- **THEN** se conservan importes, relaciones e historial y se valida cada nueva migración

#### Scenario: Concurrencia
- **WHEN** dos conexiones independientes solicitan la misma entrega
- **THEN** solo una solicitud se acepta y se comprueba un único resultado persistido

#### Scenario: Docker ausente
- **WHEN** no hay motor Docker o no se descubre ninguna prueba de integración
- **THEN** verify falla de forma explícita y test sigue disponible sin Docker

### Requirement: Verificación automática
GitHub Actions SHALL verificar propuestas de cambio y pushes a main sin credenciales de despliegue.

#### Scenario: Pull request
- **WHEN** se abre o actualiza una pull request desde una rama o fork
- **THEN** se ejecuta la suite con permisos de lectura, sin secretos del repositorio ni acceso a entornos de despliegue

#### Scenario: Fallo visible
- **WHEN** una prueba falla en main o en una pull request
- **THEN** el trabajo queda en fallo y se conservan los informes disponibles sin publicar credenciales
