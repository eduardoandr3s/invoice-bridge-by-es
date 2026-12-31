package es.invoicebridge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi_normal;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
@ActiveProfiles("default")
class OpenApiSecurityTest {
    @Autowired MockMvc mvc;

    @Test
    void excludesCredentialsPersistenceInternalsAndNonExampleEmails() throws Exception {
        String contract = Files.readString(Path.of("docs/openapi.json"));
        // Las aserciones nunca deben volcar el contenido del contrato al registro de CI.
        for (String marker : List.of("eyJ[\\w-]+\\.eyJ[\\w-]+\\.[\\w-]+", "-----BEGIN [A-Z ]*PRIVATE KEY",
                "DB_PASSWORD|ADMIN_SECRET|READER_SECRET|PLATFORM_SECRET|jdbc:postgresql",
                "\"(password|client_secret|access_token|refresh_token)\"",
                "\"(hibernateLazyInitializer|invoice_id|company_id|validAmountOrLines|singleMode)\"",
                "es\\.invoicebridge\\.|jakarta\\.persistence\\.")) {
            assertThat(Pattern.compile(marker, Pattern.CASE_INSENSITIVE).matcher(contract).find())
                    .as("El contrato contiene un marcador restringido (%s)", marker).isFalse();
        }
        var emails = Pattern.compile("[\\w.+-]+@([\\w.-]+)").matcher(contract);
        while (emails.find()) {
            assertThat(emails.group(1).matches("example\\.(com|org|net)|[\\w.-]+\\.(example|test|invalid)"))
                    .as("Los correos de ejemplo deben usar dominios reservados").isTrue();
        }
    }

    @Test
    void hidesDocumentationAndAliasesEvenFromAdministrators() throws Exception {
        var admin = administrator();
        for (String path : List.of(
                "/v3/api-docs", "/v3/api-docs/", "/v3/api-docs.yaml", "/v3/api-docs.json",
                "/v3/api-docs/swagger-config", "/v3/api-docs/default", "/v3/api-docs.yaml/default",
                "/swagger-ui.html", "/swagger-ui", "/swagger-ui/", "/swagger-ui/index.html",
                "/swagger-ui/swagger-initializer.js", "/swagger-ui/swagger-ui.css",
                "/swagger-ui/swagger-ui-bundle.js", "/swagger-ui/oauth2-redirect.html",
                "/swagger-resources", "/swagger-resources/configuration/ui", "/v2/api-docs",
                "/openapi.json", "/docs/openapi.json")) {
            assertHidden(path, admin);
        }
    }

    @Test
    void blocksDirectAccessToInstalledSwaggerWebJars() throws Exception {
        var admin = administrator();
        var assets = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:/META-INF/resources/webjars/swagger-ui/*/index.html");
        assertThat(assets).as("WebJar de Swagger UI instalado").isNotEmpty();
        for (var asset : assets) {
            String url = asset.getURL().toString();
            String directory = url.substring(url.lastIndexOf("/webjars/"), url.lastIndexOf('/') + 1);
            for (String file : List.of("index.html", "swagger-ui.css", "swagger-ui-bundle.js", "swagger-initializer.js")) {
                assertHidden(directory + file, admin);
                assertHidden("/webjars/swagger-ui/" + file, admin);
            }
        }
    }

    private void assertHidden(String path, String admin) throws Exception {
        var anonymous = mvc.perform(get(path)).andReturn().getResponse();
        assertThat(anonymous.getStatus()).as("GET anónimo %s", path).isIn(401, 403, 404);
        for (var request : List.of(get(path), head(path))) {
            var result = mvc.perform(request.header(AUTHORIZATION, admin)).andReturn();
            assertThat(result.getResponse().getStatus()).as("%s %s", result.getRequest().getMethod(), path)
                    .isIn(403, 404);
        }
    }

    @Test
    void keepsBusinessRoutesAuthenticatedAndRoleRestricted() throws Exception {
        mvc.perform(get("/api/invoices")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/invoices").header(AUTHORIZATION, administrator())).andExpect(status().isOk());
        mvc.perform(post("/api/companies").header(AUTHORIZATION, new JwtIssuer.Accounts().reader())
                        .contentType(APPLICATION_JSON).content("{\"name\":\"Demo\"}"))
                .andExpect(status().isForbidden());
    }

    private String administrator() {
        var accounts = new JwtIssuer.Accounts();
        accounts.include(1L);
        return accounts.admin();
    }
}
