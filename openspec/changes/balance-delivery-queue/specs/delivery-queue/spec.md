# Spec Delta

## ADDED Requirements

### Requirement: Reparto entre empresas
La cola SHALL alternar los intentos de cada proveedor entre las empresas con trabajos vencidos, empezando por la que lleva más tiempo sin turno en ese proveedor.

#### Scenario: Empresa con muchos envíos
- **WHEN** una empresa tiene 60 trabajos vencidos y otra acepta después uno para el mismo proveedor
- **THEN** el siguiente hilo que queda libre intenta el de la segunda empresa

#### Scenario: Turno rotatorio
- **WHEN** tres empresas tienen varios trabajos vencidos del mismo proveedor y los atiende un solo hilo
- **THEN** cada una recibe un intento antes de que ninguna reciba el segundo

#### Scenario: Orden dentro de la empresa
- **WHEN** a una empresa con varios trabajos vencidos le llega el turno
- **THEN** se intenta el que venció antes

#### Scenario: Reintentos y recuperaciones
- **WHEN** una empresa tiene un reintento o una reserva vencidos y otra lleva más tiempo sin turno
- **THEN** se atiende primero a la otra y el reintento o la recuperación consumen el turno de su empresa

#### Scenario: Regreso tras inactividad
- **WHEN** una empresa que llevaba tiempo sin envíos acepta varios a la vez
- **THEN** recibe un turno y pasa al final, sin compensación por el tiempo inactivo

#### Scenario: Una sola empresa
- **WHEN** solo una empresa tiene trabajos vencidos de un proveedor
- **THEN** puede ocupar todos los hilos de ese proveedor a la vez

#### Scenario: Hilos simultáneos
- **WHEN** varios hilos reclaman trabajos a la vez
- **THEN** cada uno obtiene un trabajo distinto sin esperar a los demás y solo coinciden en una empresa si ninguna otra con trabajos libres tiene el turno disponible

#### Scenario: Turnos por proveedor
- **WHEN** una empresa acaba de recibir un turno en un proveedor y tiene un trabajo vencido en otro
- **THEN** su posición en el segundo no cambia

#### Scenario: Cola anterior a la actualización
- **WHEN** arranca la versión con reparto y hay trabajos aceptados por la versión anterior
- **THEN** esos trabajos participan en el reparto sin repetir la solicitud

#### Scenario: Solicitud sin confirmar
- **WHEN** la solicitud de envío se revierte
- **THEN** no queda un turno para esa empresa si no lo tenía
