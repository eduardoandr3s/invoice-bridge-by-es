package es.invoicebridge.security.api;

import java.util.Set;
import org.springframework.security.access.AccessDeniedException;

public interface CompanyAccess {
    String subject();
    void requirePlatformAdmin();
    Set<Long> companies();
    Set<Long> administered();

    default void requireAdmin(long companyId) {
        if (!administered().contains(companyId)) {
            throw new AccessDeniedException("Se requiere administración de la empresa");
        }
    }
}
