package io.kalachakra.dispatch.app;

import io.kalachakra.dispatch.persistence.PlatformStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:dependency-api;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class DependencyApiTest {
    @Autowired MockMvc mvc;
    @Autowired PlatformStore db;
    @Test void configurationAuditAndTenantBoundaries() throws Exception {
        String jobs="/api/tenants/finance/jobs";
        db.createTenant("finance");db.createGroup("finance","batch");
        for(var job:java.util.List.of("a","b")){
            mvc.perform(post(jobs).contentType("application/json").content("""
                {"id":"%s","groupId":"batch","handler":"echo","payload":"hello","maxAttempts":1,
                "cron":"0 9 * * *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1}
                """.formatted(job))).andExpect(status().isCreated());
        }
        String policy=jobs+"/b/dependencies";
        mvc.perform(put(policy).contentType("application/json").content("""
            {"prerequisiteJobIds":["a"],"maxWaitSeconds":60}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.prerequisiteJobIds[0]").value("a"));
        mvc.perform(get(policy)).andExpect(status().isOk()).andExpect(jsonPath("$.maxWaitSeconds").value(60));
        mvc.perform(put(jobs+"/a/dependencies").contentType("application/json").content("""
            {"prerequisiteJobIds":["b"],"maxWaitSeconds":60}
            """)).andExpect(status().isBadRequest());
        String id=db.scheduler.trigger("finance.b").id();
        String execution=jobs+"/b/executions/"+id+"/dependencies";
        mvc.perform(get(execution)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAITING_DEPENDENCY"))
            .andExpect(jsonPath("$.requirements[0].prerequisiteJobId").value("a"));
        mvc.perform(get("/api/tenants/other/jobs/b/executions/"+id+"/dependencies")).andExpect(status().isNotFound());
        mvc.perform(put(policy).contentType("application/json").content("""
            {"prerequisiteJobIds":[],"maxWaitSeconds":0}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.maxWaitSeconds").value(0));
        mvc.perform(get(execution)).andExpect(status().isOk()).andExpect(jsonPath("$.requirements[0].prerequisiteJobId").value("a"));
    }
}
