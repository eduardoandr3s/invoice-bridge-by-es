# company-access Specification

## Purpose
Autenticar identidades individuales y restringir cada consulta y escritura a las empresas autorizadas.

## Requirements

### Requirement: Autenticación Bearer
La API SHALL validar firma, algoritmo permitido, emisor, audiencia, sujeto y vigencia de cada token de acceso.

#### Scenario: Credenciales rechazadas
- **WHEN** se accede a una ruta de negocio sin JWT, con Basic o con JWT inválido, caducado o de otra audiencia
- **THEN** la API devuelve 401 sin ejecutar la operación

#### Scenario: Acceso válido
- **WHEN** el sujeto presenta un JWT válido con permiso de lectura
- **THEN** puede consultar sus empresas sin crear sesión

### Requirement: Alcance de las operaciones
El servicio SHALL comprobar los permisos sobre la empresa efectiva de cada recurso.

#### Scenario: Roles distintos
- **WHEN** un administrador de A y lector de B intenta enviar una factura de B
- **THEN** recibe 403 y no se genera ningún intento

#### Scenario: Recurso ajeno
- **WHEN** un usuario exclusivo de A consulta o envía una factura de B o crea una factura para un cliente de B
- **THEN** recibe 404 sin revelar existencia ni modificar datos

#### Scenario: Listados
- **WHEN** un lector de A consulta empresas, clientes, facturas y operaciones
- **THEN** solo obtiene registros de A

#### Scenario: Alta de empresa
- **WHEN** un administrador de empresa sin PLATFORM_ADMIN solicita crear otra empresa
- **THEN** recibe 403 y la misma alta con PLATFORM_ADMIN válido devuelve 201

### Requirement: Auditoría aislada
El registro SHALL asociar cada escritura a la empresa autorizada y al sujeto autenticado.

#### Scenario: Identidades coincidentes
- **WHEN** se migran un cliente y una factura con el mismo ID en empresas distintas
- **THEN** cada operación se atribuye según su acción y los casos ambiguos quedan fuera de los listados

#### Scenario: Suplantación
- **WHEN** el cuerpo indica otro actor u otra empresa para una factura
- **THEN** esos campos no alteran el sujeto ni la empresa del cliente autorizado
