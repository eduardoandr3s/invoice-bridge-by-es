package es.invoicebridge.security.internal;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    JwtDecoder decoder(@Value("${bridge.issuer}") String issuer,
                       @Value("${bridge.jwk-set-uri}") String keys) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(keys).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(issuer),
                jwt -> validClaims(jwt) ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
        return decoder;
    }

    private boolean validClaims(Jwt jwt) {
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank() || subject.length() > 255
                || subject.chars().anyMatch(Character::isISOControl)
                || jwt.getExpiresAt() == null || jwt.getAudience() == null
                || !jwt.getAudience().contains("invoicebridge")) return false;

        Object roles = jwt.getClaims().getOrDefault("roles", List.of());
        Object memberships = jwt.getClaims().getOrDefault("memberships", Map.of());
        if (!(roles instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)
                || !(memberships instanceof Map<?, ?> map)) return false;
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !validId(key)
                    || !("ADMIN".equals(entry.getValue()) || "READER".equals(entry.getValue()))) return false;
        }
        return true;
    }

    private boolean validId(String key) {
        try {
            long id = Long.parseLong(key);
            return id > 0 && Long.toString(id).equals(key);
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private JwtAuthenticationToken authentication(Jwt jwt) {
        boolean platform = jwt.getClaim("roles") instanceof List<?> roles && roles.contains("PLATFORM_ADMIN");
        return new JwtAuthenticationToken(jwt, platform
                ? List.of(new SimpleGrantedAuthority("PLATFORM_ADMIN")) : List.of());
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, Environment environment) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .oauth2ResourceServer(resource -> resource
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(this::authentication))
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                        }))
                // Browser forms cannot submit application/json. Keep cross-origin requests disabled.
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    if (environment.matchesProfiles("local")) {
                        auth.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/swagger-config",
                                "/swagger-ui/**").permitAll();
                    }
                    auth.requestMatchers(HttpMethod.POST, "/api/companies").hasAuthority("PLATFORM_ADMIN")
                            .requestMatchers("/api/**").authenticated()
                            .anyRequest().denyAll();
                })
                .addFilterAfter(requireJson(), AuthorizationFilter.class)
                .build();
    }

    private Filter requireJson() {
        return (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            if (http.getDispatcherType() == DispatcherType.REQUEST
                    && !"GET".equals(http.getMethod()) && !"HEAD".equals(http.getMethod())
                    && !isJson(http.getContentType())) {
                ((HttpServletResponse) response).sendError(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
                return;
            }
            chain.doFilter(request, response);
        };
    }

    private boolean isJson(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            var type = MediaType.parseMediaType(contentType);
            return "application".equalsIgnoreCase(type.getType()) && "json".equalsIgnoreCase(type.getSubtype());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
