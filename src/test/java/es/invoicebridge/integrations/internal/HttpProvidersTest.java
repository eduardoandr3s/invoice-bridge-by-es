package es.invoicebridge.integrations.internal;

import es.invoicebridge.InvoiceBridge;
import es.invoicebridge.integrations.api.DeliveryGateway;
import es.invoicebridge.integrations.api.Provider;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import org.assertj.core.util.Throwables;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Arranca con SpringApplication para revisar también el informe de error que se escribe en la consola. */
@ExtendWith(OutputCaptureExtension.class)
class HttpProvidersTest {
    /** Forma parte de todas las credenciales y de los datos sensibles de las URL. No debe aparecer en ninguna salida. */
    private static final String SECRET = "reservada";
    private static final String PROVIDERS = "bridge.delivery.http.providers.";

    private final Map<String, String> settings = new TreeMap<>();

    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    @Import({HttpGateway.class, SimulatedGateway.class})
    static class Adapters {}

    @BeforeEach
    void configureEveryAlias() {
        settings.put("bridge.delivery.mode", "http");
        for (var provider : Provider.values()) {
            settings.put(PROVIDERS + provider + ".url", "https://" + provider.name().toLowerCase() + ".example.org/deliveries");
            settings.put(PROVIDERS + provider + ".token", SECRET + "-" + provider);
        }
    }

    @Test
    void startsWithTlsDestinationsAndHidesCredentials(CapturedOutput output) {
        try (var context = startAdapters()) {
            assertThat(context.getBean(DeliveryGateway.class)).isInstanceOf(HttpGateway.class);
            var providers = context.getBean(HttpProviders.class);
            assertThat(providers.allowPlaintext()).isFalse();
            assertThat(providers.providers().get(Provider.FAIL).token()).isEqualTo(SECRET + "-FAIL");
            assertThat(providers.toString()).doesNotContain(SECRET);
        }
        assertThat(output.getAll()).doesNotContain(SECRET);
    }

    @ParameterizedTest
    @CsvSource({"SUCCESS,url", "SUCCESS,token", "FAIL,url", "FAIL,token", "RECOVER,url", "RECOVER,token"})
    void rejectsMissingDestinationsAndCredentials(String alias, String property, CapturedOutput output) {
        settings.remove(PROVIDERS + alias + "." + property);
        assertRejected("Falta el destino o la credencial de " + alias, output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "reservada con espacio", "reservada\nX-Extra: 1", "reservada\r\nX-Extra: 1", "reservada\u0000", "reservada-ñ"})
    void rejectsCredentialsThatDoNotFitInAHeader(String token, CapturedOutput output) {
        settings.put(PROVIDERS + "RECOVER.token", token);
        assertRejected("La credencial de RECOVER no es válida", output);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "reservada", "https://", "https:///reservada", "//reservada.example.org/deliveries",
            "https://reservada .example.org", "https://usuario:reservada@example.org/deliveries",
            "https://example.org/deliveries?clave=reservada", "https://example.org/deliveries#reservada",
            "http://reservada.example.org/deliveries", "ftp://reservada.example.org/deliveries", "file:///etc/reservada",
            "https://reservada.example.org:0/deliveries", "https://reservada.example.org:99999/deliveries"})
    void rejectsDestinationsThatAreNotPlainHttpsUrls(String url, CapturedOutput output) {
        settings.put(PROVIDERS + "SUCCESS.url", url);
        assertRejected("El destino de SUCCESS ", output);
    }

    @Test
    void admitsPlaintextOnlyWhenAllowedExplicitly(CapturedOutput output) {
        settings.put("bridge.delivery.http.allow-plaintext", "true");
        settings.put(PROVIDERS + "SUCCESS.url", "http://provider-success:8080/deliveries");
        startAdapters().close();
        settings.put(PROVIDERS + "SUCCESS.url", "ftp://provider-success/deliveries");
        assertRejected("El destino de SUCCESS debe usar HTTPS", output);
    }

    @Test
    void rejectsCredentialsUnderAnUnknownAlias(CapturedOutput output) {
        settings.put(PROVIDERS + "OTHER.token", SECRET);
        assertRejected("OTHER", output);
    }

    @Test
    void rejectsACredentialGivenAsTheWholeAlias(CapturedOutput output) {
        settings.remove(PROVIDERS + "FAIL.url");
        settings.remove(PROVIDERS + "FAIL.token");
        settings.put(PROVIDERS + "FAIL", SECRET);
        assertRejected("bridge.delivery.http.providers.fail", output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ftp", "https"})
    void applicationDoesNotStartWithAnUnknownMode(String mode, CapturedOutput output) {
        settings.put("bridge.delivery.mode", mode);
        assertRejected(catchThrowable(() -> startApplication().close()), DeliveryGateway.class.getName(), output);
    }

    @Test
    void applicationDoesNotStartWithoutACredential(CapturedOutput output) {
        settings.remove(PROVIDERS + "RECOVER.token");
        assertRejected(catchThrowable(() -> startApplication().close()),
                "Falta el destino o la credencial de RECOVER", output);
    }

    private void assertRejected(String reason, CapturedOutput output) {
        assertRejected(catchThrowable(() -> startAdapters().close()), reason, output);
    }

    private static void assertRejected(Throwable failure, String reason, CapturedOutput output) {
        assertThat(failure).isNotNull();
        assertThat(Throwables.getStackTrace(failure)).doesNotContain(SECRET);
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START", reason).doesNotContain(SECRET);
    }

    private ConfigurableApplicationContext startAdapters() {
        return new SpringApplicationBuilder(Adapters.class).web(WebApplicationType.NONE).run(arguments());
    }

    private ConfigurableApplicationContext startApplication() {
        settings.put("server.port", "0");
        settings.put("spring.datasource.url", "jdbc:h2:mem:startup;MODE=PostgreSQL");
        settings.put("spring.datasource.username", "sa");
        settings.put("spring.datasource.password", "");
        settings.put("bridge.issuer", "https://issuer.example.org");
        settings.put("bridge.jwk-set-uri", "https://issuer.example.org/jwks");
        return new SpringApplicationBuilder(InvoiceBridge.class)
                .initializers(context -> context.getBeanFactory().registerSingleton("productionOnly", new ProductionOnly()))
                .run(arguments());
    }

    private String[] arguments() {
        return settings.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new);
    }

    /** Evita que la aplicación registre configuraciones de otras pruebas al explorar el classpath. */
    private static class ProductionOnly extends TypeExcludeFilter {
        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            return reader.getResource().getURL().getPath().contains("/test-classes/");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ProductionOnly;
        }

        @Override
        public int hashCode() {
            return ProductionOnly.class.hashCode();
        }
    }
}
