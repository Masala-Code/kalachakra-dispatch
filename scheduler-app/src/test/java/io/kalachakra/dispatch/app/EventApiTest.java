package io.kalachakra.dispatch.app;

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
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:events-api;DB_CLOSE_DELAY=-1",
    "kalachakra.event-tokens.finance=event-secret-for-tests-only-1234567890",
    "kalachakra.executor-tokens.finance=executor-secret-for-tests-only-1234567890"})
@AutoConfigureMockMvc
class EventApiTest {
    @Autowired MockMvc mvc;
    @Test void eventApiAndAuthorization()throws Exception{
        String auth="Bearer event-secret-for-tests-only-1234567890", base="/api/tenants/finance";
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"finance\"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"/groups").contentType("application/json").content("{\"id\":\"linux\"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"/jobs").contentType("application/json").content("""
            {"id":"report","groupId":"linux","handler":"echo","payload":"hello","maxAttempts":1,
             "triggerType":"EVENT","eventName":"FILE_RECEIVED","zone":"UTC"}
            """)).andExpect(status().isCreated()).andExpect(jsonPath("$.settings.trigger").value("EVENT"));
        String body="{\"eventId\":\"file-001\",\"eventName\":\"FILE_RECEIVED\",\"source\":\"transfer\"}";
        mvc.perform(post(base+"/events").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post(base+"/events").header("Authorization","Bearer executor-secret-for-tests-only-1234567890").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post(base+"/events").header("Authorization",auth).contentType("application/json").content(body))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.receipt.triggeredJobs").value(1)).andExpect(jsonPath("$.duplicate").value(false));
        mvc.perform(post(base+"/events").header("Authorization",auth).contentType("application/json").content(body))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(post(base+"/events").header("Authorization",auth).contentType("application/json").content(body.replace("transfer","other"))).andExpect(status().isConflict());
        mvc.perform(get(base+"/events").header("Authorization",auth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(base+"/events/file-001").header("Authorization",auth)).andExpect(status().isOk()).andExpect(jsonPath("$.executions[0].status").value("PENDING"));
        mvc.perform(get("/api/tenants/risk/events/file-001").header("Authorization",auth)).andExpect(status().isUnauthorized());
        mvc.perform(get(base+"/jobs/report/executions")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(put(base+"/jobs/report/trigger-type").contentType("application/json").content("{\"type\":\"EVENT\",\"eventName\":\"NEXT_FILE\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.settings.eventName").value("NEXT_FILE"));
    }
}
