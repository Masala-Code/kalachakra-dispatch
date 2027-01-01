package io.kalachakra.dispatch.app;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:openapi-test;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class OpenApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test void everyApiHasMatchingDocumentationAndExample()throws Exception{
        var spec=mapper.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var paths=spec.path("paths");
        JsonNode catalog;
        try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/api-catalog.json"))){catalog=mapper.readTree(in);}
        int operations=0;
        for(var path:paths)for(var method:List.of("get","post","put","delete","patch"))if(path.has(method))operations++;
        assertEquals(47,operations);assertEquals(47,catalog.size());
        for(var item:catalog){
            String label=item.path("method").asText()+" "+item.path("path").asText();
            var op=paths.path(item.path("path").asText()).path(item.path("method").asText().toLowerCase(Locale.ROOT));
            assertFalse(op.isMissingNode(),label);
            assertEquals(item.path("summary").asText(),op.path("summary").asText(),label);
            assertTrue(op.path("responses").has(item.path("status").asText()),label);
            for(var error:item.path("errors"))assertTrue(op.path("responses").has(error.asText()),label);
            if(item.has("body"))assertFalse(op.path("requestBody").path("content").path("application/json").path("example").isMissingNode(),label);
            if(item.path("eventSecurity").asBoolean())assertTrue(op.path("security").get(0).has("eventBearer"),label);
            if(item.path("security").asBoolean())assertTrue(op.path("security").get(0).has("tenantBearer"),label);
            if(item.has("multipart"))assertEquals("binary",op.path("requestBody").path("content").path("multipart/form-data").path("schema").path("properties").path("file").path("format").asText(),label);
            if(item.has("download"))assertEquals("binary",op.path("responses").path("200").path("content").path(item.path("download").path("type").asText()).path("schema").path("format").asText(),label);
        }
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
        assertEquals("bearer",spec.path("components").path("securitySchemes").path("tenantBearer").path("scheme").asText());
        assertFalse(spec.path("components").path("schemas").path("CalendarInput").isMissingNode());
    }
}
