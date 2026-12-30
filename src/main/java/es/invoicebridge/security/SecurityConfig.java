package es.invoicebridge.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.util.Assert;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    InMemoryUserDetailsManager users(@Value("${bridge.admin-password}") String admin,
                                     @Value("${bridge.reader-password}") String reader) {
        Assert.hasText(admin, "Missing admin password");
        Assert.hasText(reader, "Missing reader password");
        var encoder = new BCryptPasswordEncoder();
        return new InMemoryUserDetailsManager(
                User.withUsername("admin").password("{bcrypt}" + encoder.encode(admin)).roles("ADMIN").build(),
                User.withUsername("reader").password("{bcrypt}" + encoder.encode(reader)).roles("READER").build());
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .httpBasic(Customizer.withDefaults())
                // Browser forms cannot submit application/json. Keep cross-origin requests disabled.
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/**").authenticated()
                        .requestMatchers(HttpMethod.HEAD, "/**").authenticated()
                        .anyRequest().hasRole("ADMIN"))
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
