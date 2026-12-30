package io.kalachakra.dispatch.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import java.time.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:forecast-api;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class ForecastApiTest {
    @Autowired MockMvc mvc;
    @Test void tenantCompositionForecastAndLegacyReassignment()throws Exception {
        String base="/api/tenants/global";
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"global\"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"/groups").contentType("application/json").content("{\"id\":\"linux\"}")).andExpect(status().isCreated());
        for(var id:new String[]{"india","uk","blackout"}){
            mvc.perform(post(base+"/calendars").contentType("application/json").content("""
                {"id":"%s","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"fiscalYearStartMonth":4}
                """.formatted(id))).andExpect(status().isCreated());
        }
        mvc.perform(post(base+"/jobs").contentType("application/json").content("""
             {"id":"settlement","groupId":"linux","handler":"echo","payload":"data","maxAttempts":2,"cron":"0 9 * * *","zone":"Asia/Kolkata","policy":"FIRE_ONCE","catchUpLimit":5}
             """)).andExpect(status().isCreated());
        String job=base+"/jobs/settlement";
        mvc.perform(put(job+"/calendars").contentType("application/json").content("""
             {"mode":"AND","include":["india","uk"],"exclude":["blackout"],"rule":"BUSINESS_DAY"}
             """)).andExpect(status().isOk()).andExpect(jsonPath("$.calendarComposition.include.length()").value(2));
        var from=Instant.now().plus(Duration.ofDays(2));var to=from.plus(Duration.ofDays(14));
        mvc.perform(get(job+"/forecast").param("from",from.toString()).param("to",to.toString()).param("limit","3")).andExpect(status().isOk()).andExpect(jsonPath("$.occurrences.length()").value(3)).andExpect(jsonPath("$.truncated").value(true)).andExpect(jsonPath("$.occurrences[0].zone").value("Asia/Kolkata"));
        mvc.perform(get(base+"/forecast").param("from",from.toString()).param("to",to.toString())).andExpect(status().isOk()).andExpect(jsonPath("$.occurrences.length()").value(10));
        mvc.perform(get(job+"/executions")).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(base+"/calendars/blackout/impact")).andExpect(status().isOk()).andExpect(jsonPath("$[0].scheduleId").value("global.settlement"));
        mvc.perform(put(job+"/calendars").contentType("application/json").content("{\"mode\":\"OR\",\"include\":[\"risk.uk\"],\"rule\":\"BUSINESS_DAY\"}")).andExpect(status().isBadRequest());
        mvc.perform(get(job)).andExpect(jsonPath("$.calendarComposition.include.length()").value(2));
        mvc.perform(put(job+"/calendar").contentType("application/json").content("{\"id\":\"india\",\"rule\":\"BUSINESS_DAY\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.calendarId").value("global.india")).andExpect(jsonPath("$.calendarComposition").isEmpty());
        mvc.perform(get(base+"/calendars/blackout/impact")).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/tenants/risk/forecast").param("to",to.toString())).andExpect(status().isNotFound());
        mvc.perform(get(job+"/forecast").param("from",from.toString()).param("to",from.plus(Duration.ofDays(367)).toString())).andExpect(status().isBadRequest());
    }
}
