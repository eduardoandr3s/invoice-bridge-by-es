package es.invoicebridge;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

@TestConfiguration(proxyBeanMethods = false)
class JwtIssuer implements DisposableBean {
    static final RSAKey KEY = generateKey();
    private final HttpServer server;

    JwtIssuer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] jwks = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/jwks", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
            }
        });
        server.start();
    }

    @Bean
    DynamicPropertyRegistrar jwtProperties() {
        return properties -> {
            properties.add("bridge.issuer", () -> "https://issuer.example.org");
            properties.add("bridge.jwk-set-uri", () -> "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks");
        };
    }

    @Override
    public void destroy() {
        server.stop(0);
    }

    static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    static JWTClaimsSet.Builder claims(String subject) {
        return new JWTClaimsSet.Builder()
                .issuer("https://issuer.example.org")
                .subject(subject)
                .audience("invoicebridge")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)));
    }

    static String bearer(JWTClaimsSet.Builder claims) {
        return sign(claims, KEY, JWSAlgorithm.RS256);
    }

    static String sign(JWTClaimsSet.Builder claims, RSAKey key, JWSAlgorithm algorithm) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(key.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(key));
            return "Bearer " + jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    // Cada prueba obtiene permisos únicamente sobre las empresas que va creando.
    static class Accounts {
        private final Map<String, String> admins = new HashMap<>();
        private final Map<String, String> readers = new HashMap<>();

        void include(long companyId) {
            admins.put(Long.toString(companyId), "ADMIN");
            readers.put(Long.toString(companyId), "READER");
        }

        String admin() {
            return bearer(claims("admin").claim("roles", List.of("PLATFORM_ADMIN")).claim("memberships", admins));
        }

        String reader() {
            return bearer(claims("reader").claim("memberships", readers));
        }
    }
}
