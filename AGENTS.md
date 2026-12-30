# Desarrollo de InvoiceBridge

Para cambios funcionales, revisa las especificaciones de openspec y prepara propuesta, diseño, escenarios y tareas antes de implementar. Mantén en español la documentación del proyecto. Valida el cambio con openspec validate <nombre> --strict.

Utiliza dos subagentes para los cambios funcionales.

- QA revisa los escenarios y añade pruebas JUnit, Mockito o MockMvc. Incluye errores y regresiones.
- Seguridad revisa permisos, exposición de datos y secretos, validaciones y límites de confianza. Documenta los riesgos pendientes.

El agente principal coordina los archivos de cada uno, integra los cambios y ejecuta ./mvnw verify con Java 21. Si cambia la persistencia o el despliegue, comprueba también scripts/smoke.sh con el puerto 8080 libre. Mantén las migraciones existentes y añade versiones nuevas para cambios de esquema.
