package io.kalachakra.dispatch.app;

import io.kalachakra.dispatch.persistence.PlatformStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:deadline-api;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class DeadlineApiTest {
    @Autowired MockMvc mvc;
    @Autowired PlatformStore db;
    @Autowired DataSource ds;
    @Test void registrationAndTenantScopedDeadlineHistory()throws Exception{
        String base="/api/tenants/finance";
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"finance\"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"/groups").contentType("application/json").content("{\"id\":\"batch\"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"/jobs").contentType("application/json").content("""
            {"id":"report","groupId":"batch","handler":"echo","payload":"hello","maxAttempts":1,"cron":"0 9 * * *",
            "zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1,
            "deadline":{"reference":"SCHEDULED_TIME","intervalSeconds":1800,"alertType":"EMAIL","alertDestination":"ops@example.com"}}
            """)).andExpect(status().isCreated());
        String job=base+"/jobs/report";
        mvc.perform(get(job+"/deadline")).andExpect(status().isOk()).andExpect(jsonPath("$.deadline.alertType").value("EMAIL"));
        mvc.perform(post(job+"/trigger")).andExpect(status().isAccepted());
        new JdbcTemplate(ds).update("UPDATE executions SET deadline_at=0");
        db.deadlines.monitor(10);
        mvc.perform(get(job+"/executions")).andExpect(status().isOk()).andExpect(jsonPath("$[0].deadlineStatus").value("BREACHED"));
        mvc.perform(get(job+"/deadline-alerts")).andExpect(status().isOk()).andExpect(jsonPath("$[0].deliveryStatus").value("READY"));
        mvc.perform(get("/api/tenants/other/jobs/report/deadline-alerts")).andExpect(status().isNotFound());
        mvc.perform(put(job+"/deadline").contentType("application/json").content("{\"deadline\":null}")).andExpect(status().isOk());
        mvc.perform(get(job+"/deadline-alerts")).andExpect(jsonPath("$[0].deliveryStatus").value("READY"));
    }
}
