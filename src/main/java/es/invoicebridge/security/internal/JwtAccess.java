package es.invoicebridge.security.internal;

import es.invoicebridge.security.api.CompanyAccess;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

@Component
@RequestScope
class JwtAccess implements CompanyAccess {
    private final String subject;
    private final Set<Long> companies = new HashSet<>();
    private final Set<Long> administered = new HashSet<>();

    JwtAccess() {
        var jwt = (Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        subject = jwt.getSubject();
        if (jwt.getClaim("memberships") instanceof Map<?, ?> memberships) {
            memberships.forEach((key, role) -> {
                long id = Long.parseLong((String) key);
                companies.add(id);
                if ("ADMIN".equals(role)) administered.add(id);
            });
        }
    }

    public void requirePlatformAdmin() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication.getAuthorities().stream().noneMatch(a -> "PLATFORM_ADMIN".equals(a.getAuthority()))) {
            throw new AccessDeniedException("Se requiere administración de plataforma");
        }
    }

    public String subject() { return subject; }
    public Set<Long> companies() { return Set.copyOf(companies); }
    public Set<Long> administered() { return Set.copyOf(administered); }
}
