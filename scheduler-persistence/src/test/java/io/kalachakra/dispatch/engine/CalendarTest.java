package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CalendarTest {
    @Test void rulesAndOverrides(){
        var cal=new SingleBusinessCalendar("finance.india",EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),Set.of(LocalDate.parse("2026-12-31")),Set.of(LocalDate.parse("2026-12-26")),4);
        assertTrue(cal.isBusinessDay(LocalDate.parse("2026-12-26")));
        assertFalse(cal.isBusinessDay(LocalDate.parse("2026-12-27")));
        assertTrue(cal.allows(LocalDate.parse("2026-12-30"),BusinessCalendar.Rule.LAST_BUSINESS_DAY));
        assertTrue(cal.allows(LocalDate.parse("2026-12-30"),BusinessCalendar.Rule.LAST_FISCAL_QUARTER_DAY));
        assertTrue(cal.allows(LocalDate.parse("2026-12-01"),BusinessCalendar.Rule.FIRST_BUSINESS_DAY));
    }
    @Test void calendarPersistAndSchedule()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();
        var cal=new SingleBusinessCalendar("cal",EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),Set.of(LocalDate.parse("2026-12-28")),Set.of(),1);
        db.createCalendar(cal);assertEquals(cal,db.calendar("cal").orElseThrow());
        var friday=Instant.parse("2026-12-25T09:00:00Z");
        db.insert(new Schedule("job","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,friday,0,"cal",BusinessCalendar.Rule.BUSINESS_DAY));
        assertEquals(1,new Scheduler(db,Duration.ZERO).tickAt(friday,10));
        assertEquals(Instant.parse("2026-12-29T09:00:00Z"),db.get("job").orElseThrow().nextFire());
        assertEquals("cal",db.get("job").orElseThrow().calendarId());
    }
}
