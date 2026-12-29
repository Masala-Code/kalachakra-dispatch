package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CalendarRevisionTest {
    private static LocalDate day(String s){return LocalDate.parse(s);}
    private static Instant instant(String s){return Instant.parse(s);}
    private static JdbcStore store()throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();return db;
    }
    private static SingleBusinessCalendar cal(String id,int rev,LocalDate from,LocalDate to){
        return new SingleBusinessCalendar(id,EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),Set.of(),Set.of(),4,"finance.india",rev,"India",from,to,Map.of());
    }
    @Test void revisionRoundTripAndValidity()throws Exception {
        var db=store();
        var c=new SingleBusinessCalendar("finance.india-v1",EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),Set.of(day("2027-01-26")),Set.of(day("2027-01-30")),4,"finance.india",1,"India",day("2027-01-01"),day("2027-12-31"),Map.of(day("2027-01-26"),"Republic Day"));
        db.createCalendar(c);assertEquals(c,db.calendar(c.id()).orElseThrow());
        assertEquals(List.of(c),db.calendars("finance."));
        assertFalse(c.allows(day("2028-01-03"),BusinessCalendar.Rule.BUSINESS_DAY));
        assertTrue(c.allows(day("2027-01-30"),BusinessCalendar.Rule.BUSINESS_DAY));
        assertFalse(c.allows(day("2027-01-26"),BusinessCalendar.Rule.BUSINESS_DAY));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.createCalendar(cal("finance.other",1,day("2027-01-01"),day("2027-12-31"))));
        assertTrue(db.calendar("finance.other").isEmpty());
    }
    @Test void monthlyAdjustmentAndDedup()throws Exception {
        var db=store();var c=cal("finance.india-v1",1,day("2027-01-01"),day("2027-12-31"));db.createCalendar(c);
        db.insert(new Schedule("month","0 9 31 * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,instant("2027-01-31T09:00:00Z"),0));
        db.insert(new Schedule("daily","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,instant("2027-01-30T09:00:00Z"),0));
        var s=new Scheduler(db,Duration.ZERO);
        assertEquals(instant("2027-01-29T09:00:00Z"),s.previewCalendar("month",c.id(),BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY,instant("2027-01-01T00:00:00Z")));
        assertEquals(instant("2027-02-01T09:00:00Z"),s.previewCalendar("month",c.id(),BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY,instant("2027-01-31T00:00:00Z")));
        assertEquals(instant("2027-02-01T09:00:00Z"),s.previewCalendar("daily",c.id(),BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY,instant("2027-01-29T09:00:00Z")));
        assertEquals(instant("2027-02-02T09:00:00Z"),s.previewCalendar("daily",c.id(),BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY,instant("2027-02-01T09:00:00Z")));
    }
    @Test void expirationDormantAndReassign()throws Exception {
        var db=store();var today=db.now().atOffset(ZoneOffset.UTC).toLocalDate();
        var last= today.minusDays(1);while(last.getDayOfWeek().getValue()>5)last=last.minusDays(1);
        var old=cal("finance.india-v1",1,last.minusDays(30),last);var newer=cal("finance.india-v2",2,today,today.plusDays(365));
        db.createCalendar(old);db.createCalendar(newer);
        var fire=last.atTime(9,0).toInstant(ZoneOffset.UTC);
        db.insert(new Schedule("job","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,fire,0,old.id(),BusinessCalendar.Rule.BUSINESS_DAY));
        var s=new Scheduler(db,Duration.ZERO);assertEquals(1,s.tickAt(fire,10));
        assertEquals(ScheduleSettings.NEVER,db.get("job").orElseThrow().nextFire());
        assertNotEquals(ScheduleSettings.NEVER,s.assignCalendar("job",newer.id(),BusinessCalendar.Rule.BUSINESS_DAY).nextFire());
    }
}
