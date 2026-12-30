package io.kalachakra.dispatch.app;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:execution-api;DB_CLOSE_DELAY=-1","kalachakra.executor-tokens.finance=finance-test-token-12345678901234567890","kalachakra.executor-tokens.risk=risk-test-token-12345678901234567890123"})
@AutoConfigureMockMvc
class ExecutionApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired io.kalachakra.dispatch.persistence.PlatformStore db;
    static final String AUTH="Bearer finance-test-token-12345678901234567890";
    @Test void tenantClaimReportRetryAndAudit()throws Exception{
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"finance\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/finance/groups").contentType("application/json").content("{\"id\":\"linux\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/finance/jobs").contentType("application/json").content("""
          {"id":"report","groupId":"linux","handler":"echo","payload":"data","maxAttempts":2,"cron":"0 9 * * *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":5}
          """)).andExpect(status().isCreated());
        var body=mvc.perform(post("/api/tenants/finance/jobs/report/trigger")).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        var id=json.readTree(body).get("id").asText();var path="/api/tenants/finance/executions/"+id;
        String first=UUID.randomUUID().toString(),second=UUID.randomUUID().toString();
        var request=json.writeValueAsString(Map.of("groupId","linux","token",first,"leaseSeconds",60));
        mvc.perform(post(path+"/claim").contentType("application/json").content(request)).andExpect(status().isUnauthorized());
        mvc.perform(post(path.replace("finance","risk")+"/claim").header("Authorization","Bearer risk-test-token-12345678901234567890123").contentType("application/json").content(request)).andExpect(status().isNotFound());
        mvc.perform(post(path+"/claim").header("Authorization",AUTH).contentType("application/json").content(request)).andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("CLAIMED")).andExpect(jsonPath("$.attempt").value(1));
        mvc.perform(post(path+"/claim").header("Authorization",AUTH).contentType("application/json").content(request)).andExpect(status().isOk()).andExpect(jsonPath("$.attempt").value(1));
        mvc.perform(post(path+"/renew").header("Authorization",AUTH).contentType("application/json").content(json.writeValueAsString(Map.of("token",first,"leaseSeconds",60)))).andExpect(status().isNoContent());
        var failure=json.writeValueAsString(Map.of("token",first,"attempt",1,"outcome","RETRY","result","transient"));
        mvc.perform(post(path+"/complete").header("Authorization",AUTH).contentType("application/json").content(failure)).andExpect(status().isNoContent());
        mvc.perform(post(path+"/complete").header("Authorization",AUTH).contentType("application/json").content(failure)).andExpect(status().isNoContent());
        var req2=json.writeValueAsString(Map.of("groupId","linux","token",second,"leaseSeconds",60));
        mvc.perform(post(path+"/claim").header("Authorization",AUTH).contentType("application/json").content(req2)).andExpect(status().isOk()).andExpect(jsonPath("$.attempt").value(2));
        var success=json.writeValueAsString(Map.of("token",second,"attempt",2,"outcome","SUCCEEDED","result","done"));
        mvc.perform(post(path+"/complete").header("Authorization",AUTH).contentType("application/json").content(success)).andExpect(status().isNoContent());
        mvc.perform(post(path+"/complete").header("Authorization",AUTH).contentType("application/json").content(success)).andExpect(status().isNoContent());
        mvc.perform(post(path+"/claim").header("Authorization",AUTH).contentType("application/json").content(req2)).andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("TERMINAL")).andExpect(jsonPath("$.terminalStatus").value("SUCCEEDED"));
        mvc.perform(get("/api/tenants/finance/jobs/report/executions")).andExpect(jsonPath("$[0].status").value("SUCCEEDED")).andExpect(jsonPath("$[0].token").doesNotExist());
        mvc.perform(get("/api/tenants/finance/jobs/report/executions/"+id+"/attempts")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].status").value("RETRY")).andExpect(jsonPath("$[1].status").value("SUCCEEDED"));
    }
    @Test void authenticatedHttpCallbackAndMqClaimIsolation()throws Exception{
        String auth="Bearer risk-test-token-12345678901234567890123";
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"risk\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/risk/jobs").contentType("application/json").content("""
          {"id":"async","dispatchType":"HTTP","http":{"url":"https://example.org/task","callbackTimeoutSeconds":30},
           "maxAttempts":1,"cron":"0 9 * * *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":1}
          """)).andExpect(status().isCreated());
        var id=json.readTree(mvc.perform(post("/api/tenants/risk/jobs/async/trigger")).andExpect(status().isAccepted())
            .andReturn().getResponse().getContentAsString()).get("id").asText();
        var claim=db.claimHttp(id,java.time.Duration.ofSeconds(90)).orElseThrow();
        String token=claim.execution().token(),path="/api/tenants/risk/executions/"+id;
        var mq=json.writeValueAsString(Map.of("groupId","linux","token",token,"leaseSeconds",60));
        mvc.perform(post(path+"/claim").header("Authorization",auth).contentType("application/json").content(mq))
            .andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("REJECTED"));
        var completion=json.writeValueAsString(Map.of("token",token,"attempt",1,"outcome","SUCCEEDED","result","done"));
        mvc.perform(post(path+"/complete").contentType("application/json").content(completion)).andExpect(status().isUnauthorized());
        mvc.perform(post(path.replace("risk","finance")+"/complete").header("Authorization",AUTH).contentType("application/json").content(completion)).andExpect(status().isNotFound());
        // Early callback can beat the HTTP response. Accepting 202 must preserve the terminal result.
        mvc.perform(post(path+"/complete").header("Authorization",auth).contentType("application/json").content(completion)).andExpect(status().isNoContent());
        org.junit.jupiter.api.Assertions.assertTrue(db.acceptHttp(claim));
        mvc.perform(get("/api/tenants/risk/jobs/async/executions")).andExpect(jsonPath("$[0].status").value("SUCCEEDED"))
            .andExpect(jsonPath("$[0].token").doesNotExist());
    }
}
