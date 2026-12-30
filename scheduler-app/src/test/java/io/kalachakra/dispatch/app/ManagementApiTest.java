package io.kalachakra.dispatch.app;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:api;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class ManagementApiTest {
    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Test void usesIsolatedH2Datasource()throws Exception{
        try(var connection=dataSource.getConnection()){
            assertEquals("H2",connection.getMetaData().getDatabaseProductName());
            assertEquals("jdbc:h2:mem:api",connection.getMetaData().getURL());
            assertEquals("SA",connection.getMetaData().getUserName());
        }
    }
    @Test void apiFlow()throws Exception{
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"finance\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"finance\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("Duplicate resource or invalid reference"));
        mvc.perform(post("/api/tenants/finance/groups").contentType("application/json").content("{\"id\":\"linux\"}")).andExpect(status().isCreated()).andExpect(jsonPath("$.queueName").value("kalachakra.finance.linux"));
        mvc.perform(post("/api/tenants/finance/jobs").contentType("application/json").content("""
             {"id":"report","groupId":"linux","handler":"echo","payload":"hello","maxAttempts":3,"cron":"0 9 * * MON-FRI","zone":"Asia/Kolkata","policy":"FIRE_ONCE","catchUpLimit":10}
             """)).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/finance/jobs/report/trigger")).andExpect(status().isAccepted());
        mvc.perform(get("/api/tenants/finance/jobs/report/executions")).andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("PENDING"));
        mvc.perform(post("/api/tenants/finance/jobs/report/pause")).andExpect(status().isNoContent());
        mvc.perform(get("/api/tenants/finance/jobs/report")).andExpect(jsonPath("$.paused").value(true));
        mvc.perform(post("/api/tenants/finance/calendars").contentType("application/json").content("""
          {"id":"india","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"holidays":["2027-01-01"],"fiscalYearStartMonth":4}
          """)).andExpect(status().isCreated());
        mvc.perform(put("/api/tenants/finance/jobs/report/calendar").contentType("application/json").content("{\"id\":\"india\",\"rule\":\"BUSINESS_DAY\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/tenants/finance/jobs/report/window").contentType("application/json").content("{\"start\":\"08:00\",\"end\":\"18:00\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/tenants/finance/jobs/report/overlap").contentType("application/json").content("{\"policy\":\"WAIT\",\"concurrency\":1}")).andExpect(status().isOk());
        mvc.perform(put("/api/tenants/finance/jobs/report/trigger-type").contentType("application/json").content("{\"type\":\"FIXED_RATE\",\"start\":\"2027-01-04T04:00:00Z\",\"intervalMs\":3600000}")).andExpect(status().isOk());
        mvc.perform(put("/api/tenants/finance/jobs/report/recovery").contentType("application/json").content("{\"policy\":\"HOLD\",\"catchUpLimit\":5,\"maxLatenessMs\":86400000}")).andExpect(status().isOk());
        mvc.perform(get("/api/tenants/finance/jobs/report/misfires")).andExpect(status().isOk());
        mvc.perform(get("/api/tenants/risk/jobs/report")).andExpect(status().isNotFound());
    }
    @Test void httpJobRegistrationWithoutGroupAndMetadata()throws Exception{
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"http-tenant\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/http-tenant/jobs").contentType("application/json").content("""
            {"id":"webhook","dispatchType":"HTTP","http":{"url":"https://example.org/task","method":"POST","timeoutSeconds":10},
             "cron":"0 9 * * *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1,"maxAttempts":1}
            """)).andExpect(status().isCreated());
        mvc.perform(get("/api/tenants/http-tenant/jobs/webhook/dispatch")).andExpect(status().isOk())
            .andExpect(jsonPath("$.dispatchType").value("HTTP")).andExpect(jsonPath("$.http.timeoutSeconds").value(10));
        mvc.perform(post("/api/tenants/http-tenant/jobs/webhook/trigger")).andExpect(status().isAccepted());
        mvc.perform(get("/api/tenants/http-tenant/jobs/webhook/executions")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].dispatchType").value("HTTP")).andExpect(jsonPath("$[0].status").value("PENDING"));
    }
}
