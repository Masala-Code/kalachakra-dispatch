package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;
import static org.junit.jupiter.api.Assertions.*;
class TriggerTest {
    @Test void onceRateAndDelay()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();var s=new Scheduler(db,Duration.ZERO);
        var start=Instant.parse("2026-12-25T09:00:00Z");
        for(var type:List.of(ScheduleSettings.Trigger.ONCE,ScheduleSettings.Trigger.FIXED_RATE,ScheduleSettings.Trigger.FIXED_DELAY)){
            var id=type.name();s.create(id,"0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.CATCH_UP,5);
            s.setTrigger(id,type,start,type==ScheduleSettings.Trigger.ONCE?0:60_000);
        }
        assertEquals(3,s.tickAt(start,3));
        assertEquals(ScheduleSettings.NEVER,db.get("ONCE").orElseThrow().nextFire());
        assertEquals(start.plusSeconds(60),db.get("FIXED_RATE").orElseThrow().nextFire());
        var delay=db.get("FIXED_DELAY").orElseThrow();assertEquals(ScheduleSettings.NEVER,delay.nextFire());
        assertTrue(s.completeFixedDelay(delay.id(),delay.settings().waitingFire(),start.plusSeconds(20)));
        assertEquals(start.plusSeconds(80),db.get(delay.id()).orElseThrow().nextFire());
        assertFalse(s.completeFixedDelay(delay.id(),delay.settings().waitingFire(),start.plusSeconds(20)));
    }
}
