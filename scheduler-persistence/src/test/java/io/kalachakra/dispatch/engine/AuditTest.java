package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.MisfireAudit;
import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.h2.jdbcx.JdbcDataSource;
import static org.junit.jupiter.api.Assertions.*;
class AuditTest {
    @Test void skipCoalesceAndCatchupLimit()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();var s=new Scheduler(db,Duration.ZERO);
        var start=Instant.parse("2026-12-25T09:00:00Z");
        for(var policy:List.of(Schedule.MisfirePolicy.SKIP,Schedule.MisfirePolicy.FIRE_ONCE,Schedule.MisfirePolicy.CATCH_UP))db.insert(new Schedule(policy.name(),"* * * * *",ZoneOffset.UTC,policy,2,false,start,0));
        assertEquals(3,s.tickAt(start.plusSeconds(300),10));
        assertEquals(MisfireAudit.Action.SKIPPED,db.audit("SKIP",10).getFirst().action());
        assertTrue(db.audit("FIRE_ONCE",10).stream().anyMatch(a->a.action()==MisfireAudit.Action.COALESCED));
        assertEquals(3,db.audit("CATCH_UP",10).size());
        assertTrue(db.audit("CATCH_UP",10).stream().anyMatch(a->a.action()==MisfireAudit.Action.CATCH_UP_LIMIT));
    }
    @Test void maxLatenessRejectsOldOneTimeTrigger()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();var s=new Scheduler(db,Duration.ZERO);
        var start=Instant.parse("2026-12-25T09:00:00Z");
        s.create("once","* * * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.HOLD,3);
        s.setTrigger("once",ScheduleSettings.Trigger.ONCE,start,0);
        s.setRecovery("once",Schedule.MisfirePolicy.HOLD,3,60_000);
        assertEquals(0,s.tickAt(start.plusSeconds(120),10));
        assertEquals(MisfireAudit.Action.TOO_LATE,db.audit("once",10).getFirst().action());
        assertEquals(ScheduleSettings.NEVER,db.get("once").orElseThrow().nextFire());
    }
}
