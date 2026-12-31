# Spec Delta

## MODIFIED Requirements

### Requirement: Reserva y conciliación
El sistema SHALL reservar cada entrega antes de la llamada y conservar los resultados inciertos hasta obtener un recibo.

#### Scenario: Envío en curso
- **WHEN** llega otra solicitud mientras la factura tiene un envío sin terminar
- **THEN** recibe 409 sin llamar al proveedor ni registrar intentos

#### Scenario: Reserva caducada
- **WHEN** el proceso cae tras la aceptación remota y la reserva vence
- **THEN** un trabajador recupera sin intervención el recibo original con la misma clave y la factura pasa a SENT

#### Scenario: Cambio de proveedor
- **WHEN** se agotan los intentos con algún timeout y se solicita otro proveedor
- **THEN** recibe 409 y la entrega conserva su clave hasta conciliar con el proveedor original

#### Scenario: Conciliación
- **WHEN** se repite el envío de una entrega incierta al mismo proveedor
- **THEN** se acepta con 202 y recupera el recibo original con la misma clave

#### Scenario: Confirmación tardía
- **WHEN** un trabajador intenta registrar su resultado después de que otro recuperó la reserva
- **THEN** se descarta y no altera el estado, el recuento ni la auditoría

#### Scenario: Fallo de auditoría
- **WHEN** no se puede registrar el resultado de un intento
- **THEN** ese intento no modifica la factura, se conservan los anteriores y la clave permite recuperar la entrega

#### Scenario: Cambio de modo
- **WHEN** se solicita en modo local una entrega pendiente de conciliar en modo HTTP
- **THEN** recibe 409 y la factura no pasa a SENT
