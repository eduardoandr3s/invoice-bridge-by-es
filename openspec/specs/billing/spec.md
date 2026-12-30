# billing Specification

## Purpose
Permitir que usuarios autorizados registren empresas, clientes y facturas, consulten su estado y auditen los intentos de envío a proveedores.

## Requirements

### Requirement: Acceso
La API SHALL permitir lectura autenticada y reservar escrituras JSON al administrador.

#### Scenario: Lector intenta crear
- **WHEN** reader envía POST a /api/companies
- **THEN** recibe 403

### Requirement: Facturación
El administrador SHALL poder registrar empresas, clientes asociados y facturas de importe positivo en EUR con número único por empresa.

#### Scenario: Número repetido
- **WHEN** se repite un número para otro cliente de la misma empresa
- **THEN** se devuelve 409

### Requirement: Envío
El sistema SHALL registrar cada intento y realizar hasta tres intentos por solicitud.

#### Scenario: Proveedor no disponible
- **WHEN** se solicita FAIL
- **THEN** la consulta devuelve FAILED y tres intentos tras el primer envío

#### Scenario: Entrega completada
- **WHEN** se solicita SUCCESS para una factura pendiente
- **THEN** pasa a SENT y futuros envíos devuelven 409

#### Scenario: Recuperación de un fallo transitorio
- **WHEN** se solicita RECOVER en una factura pendiente
- **THEN** el primer intento falla, el segundo tiene éxito y no se ejecuta el tercero

#### Scenario: Nuevo envío tras agotar los intentos
- **WHEN** se solicita SUCCESS después de un envío FAIL
- **THEN** se devuelve SENT con cuatro intentos acumulados y se mantienen las operaciones anteriores
