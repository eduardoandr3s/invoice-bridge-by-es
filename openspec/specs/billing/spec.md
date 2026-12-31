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
El sistema SHALL aceptar el envío de forma asíncrona, registrar cada intento lógico y ejecutar hasta tres intentos por solicitud.

#### Scenario: Proveedor no disponible
- **WHEN** se acepta FAIL sobre una factura pendiente
- **THEN** tras agotar el trabajo la consulta devuelve FAILED y tres intentos

#### Scenario: Entrega completada
- **WHEN** se acepta SUCCESS para una factura pendiente
- **THEN** al completar el trabajo pasa a SENT y futuros envíos devuelven 409

#### Scenario: Recuperación de un fallo transitorio
- **WHEN** se acepta RECOVER en una factura pendiente
- **THEN** el primer intento falla, el segundo tiene éxito tras la espera y no se ejecuta el tercero

#### Scenario: Nuevo envío tras agotar los intentos
- **WHEN** se acepta SUCCESS después de completar un envío FAIL simulado sin aceptación remota
- **THEN** al terminar se consulta SENT con cuatro intentos acumulados y se mantienen las operaciones anteriores
