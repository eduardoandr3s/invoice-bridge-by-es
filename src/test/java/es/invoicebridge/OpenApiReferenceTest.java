package es.invoicebridge;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(JwtIssuer.class)
@ActiveProfiles("local")
class OpenApiReferenceTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void localUiLoadsOnlyTheLocalContractAndDisablesSubmission() throws Exception {
        var html = mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("swagger-ui-bundle.js", "swagger-initializer.js", "swagger-ui.css");
        for (String file : new String[]{"swagger-ui.css", "swagger-ui-bundle.js", "swagger-ui-standalone-preset.js"}) {
            mvc.perform(get("/swagger-ui/" + file)).andExpect(status().isOk());
        }
        var initializer = mvc.perform(get("/swagger-ui/swagger-initializer.js")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(initializer).contains("/v3/api-docs/swagger-config").doesNotContain("petstore.swagger.io");
        var config = mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
                .andReturn().getResponse();
        var settings = mapper.readTree(config.getContentAsByteArray());
        assertThat(settings.required("url").asString()).isEqualTo("/v3/api-docs");
        assertThat(settings.required("supportedSubmitMethods").toString()).isEqualTo("[]");
        assertThat(settings.required("persistAuthorization").asBoolean()).isFalse();
        assertThat(settings.required("validatorUrl").asString()).isEmpty();
        mvc.perform(get("/api/invoices")).andExpect(status().isUnauthorized());
    }

    @Test
    void referenceMatchesRunningApplication() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse();
        var document = mapper.readTree(response.getContentAsByteArray());
        var path = Path.of("docs/openapi.json");
        if (Boolean.getBoolean("openapi.update")) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(document) + "\n");
        }
        assertThat(document.equals(mapper.readTree(path.toFile()))).as("Revisar el contrato y regenerar docs/openapi.json con -Dopenapi.update=true")
                .isTrue();
    }
}
