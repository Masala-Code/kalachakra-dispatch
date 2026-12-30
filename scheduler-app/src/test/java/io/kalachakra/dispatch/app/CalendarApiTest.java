package io.kalachakra.dispatch.app;

import io.kalachakra.dispatch.app.calendar.CalendarFiles;
import io.kalachakra.dispatch.domain.calendar.CalendarInput;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@TestPropertySource("classpath:application-test.properties")
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:calendar-api;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class CalendarApiTest {
    @Autowired MockMvc mvc;
    private static final String BASE="/api/tenants/calendar-test/calendars";
    private static final String JSON="""
        {"id":"india","version":2,"name":"India 2027","effectiveFrom":"2027-01-01","effectiveTo":"2027-12-31","workingDays":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],"fiscalYearStartMonth":4,"exceptions":[]}
        """;
    @Test void importExportPreviewAndRevision()throws Exception {
        mvc.perform(post("/api/tenants").contentType("application/json").content("{\"id\":\"calendar-test\"}")).andExpect(status().isCreated());
        var template=mvc.perform(get(BASE+"/template.xlsx")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        byte[] changed;
        try(var wb=new XSSFWorkbook(new ByteArrayInputStream(template));var out=new ByteArrayOutputStream()){
            var sheet=wb.getSheet("Calendar Definition");
            sheet.getRow(1).getCell(1).setCellValue("india");
            sheet.getRow(2).getCell(1).setCellValue("India 2027");
            sheet.getRow(5).getCell(1).setCellValue("2027-01-01");
            sheet.getRow(6).getCell(1).setCellValue("2027-12-31");
            var row=wb.getSheet("Calendar Exceptions").createRow(1);
            row.createCell(0).setCellValue("2027-01-26");row.createCell(1).setCellValue("NON_WORKING");row.createCell(2).setCellValue("Republic Day");
            wb.write(out);changed=out.toByteArray();
        }
        var file=new MockMultipartFile("file","india.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",changed);
        mvc.perform(multipart(BASE+"/import/xlsx").file(file)).andExpect(status().isCreated()).andExpect(jsonPath("$.key").value("india-v1"));
        mvc.perform(multipart(BASE+"/import/xlsx").file(file)).andExpect(status().isConflict());
        mvc.perform(get(BASE+"/india-v1/preview").param("year","2027")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(365)).andExpect(jsonPath("$[25].type").value("HOLIDAY")).andExpect(jsonPath("$[25].description").value("Republic Day"));
        mvc.perform(get(BASE+"/india-v1/preview").param("year","2028")).andExpect(jsonPath("$.length()").value(366)).andExpect(jsonPath("$[0].type").value("OUTSIDE_VALIDITY"));
        var exported=mvc.perform(get(BASE+"/india-v1/xlsx")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var parsed=CalendarFiles.readXlsx(new ByteArrayInputStream(exported),"calendar-test");assertEquals("Republic Day",parsed.exceptions().getFirst().description());
        var csv=new MockMultipartFile("file","dates.csv","text/csv","Date,Day Type,Description\r\n2027-01-26,NON_WORKING,\"Holiday, revised\"\r\n".getBytes(StandardCharsets.UTF_8));
        var definition=new MockMultipartFile("definition","definition.json","application/json",JSON.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart(BASE+"/import/csv").file(csv).file(definition)).andExpect(status().isCreated()).andExpect(jsonPath("$.key").value("india-v2"));
        var exportedCsv=mvc.perform(get(BASE+"/india-v2/csv")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(exportedCsv.contains("\"Holiday, revised\""));
        mvc.perform(get(BASE)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(post("/api/tenants/calendar-test/groups").contentType("application/json").content("{\"id\":\"linux\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/tenants/calendar-test/jobs").contentType("application/json").content("""
           {"id":"report","groupId":"linux","handler":"echo","payload":"data","maxAttempts":3,"cron":"0 9 * * *","zone":"UTC","policy":"FIRE_ONCE","catchUpLimit":10}
           """)).andExpect(status().isCreated());
        mvc.perform(put("/api/tenants/calendar-test/jobs/report/calendar").contentType("application/json").content("{\"id\":\"india-v1\",\"rule\":\"BUSINESS_DAY\"}")).andExpect(status().isOk());
        mvc.perform(get(BASE+"/india-v1/impact").param("candidate","india-v2")).andExpect(status().isOk()).andExpect(jsonPath("$[0].scheduleId").value("calendar-test.report"));
        mvc.perform(get("/api/tenants/calendar-test/jobs/report")).andExpect(jsonPath("$.calendarId").value("calendar-test.india-v1"));
        mvc.perform(put("/api/tenants/calendar-test/jobs/report/calendar").contentType("application/json").content("{\"id\":\"india-v2\",\"rule\":\"BUSINESS_DAY\"}")).andExpect(status().isOk());
        mvc.perform(get(BASE+"/expiry")).andExpect(status().isOk());
        mvc.perform(post(BASE+"/versions").contentType("application/json").content(JSON)).andExpect(status().isConflict());
        var invalid=JSON.replace("\"version\":2","\"version\":3").replace("\"exceptions\":[]","\"exceptions\":[{\"date\":\"2027-01-26\",\"type\":\"WORKING\"},{\"date\":\"2027-01-26\",\"type\":\"NON_WORKING\"}]");
        mvc.perform(post(BASE+"/versions").contentType("application/json").content(invalid)).andExpect(status().isBadRequest());
        mvc.perform(get(BASE)).andExpect(jsonPath("$.length()").value(2));
    }
    @Test void invalidSpreadsheetAndCsv()throws Exception {
        var input=new CalendarInput("india",1,"India",null,null,java.util.Set.of(java.time.DayOfWeek.MONDAY),1,java.util.List.of());
        var bytes=CalendarFiles.xlsx(input,"finance");
        assertThrows(IllegalArgumentException.class,()->CalendarFiles.readXlsx(new ByteArrayInputStream(bytes),"risk"));
        try(var wb=new XSSFWorkbook(new ByteArrayInputStream(bytes));var out=new ByteArrayOutputStream()){
            wb.getSheet("Calendar Definition").getRow(4).getCell(1).setCellFormula("1+1");
            wb.write(out);assertThrows(IllegalArgumentException.class,()->CalendarFiles.readXlsx(new ByteArrayInputStream(out.toByteArray()),"finance"));
        }
        assertThrows(IllegalArgumentException.class,()->CalendarFiles.readCsv(new ByteArrayInputStream("wrong,header\nabc,def".getBytes(StandardCharsets.UTF_8)),input));
    }
}
