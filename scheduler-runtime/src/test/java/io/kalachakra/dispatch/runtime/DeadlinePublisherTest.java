package io.kalachakra.dispatch.runtime;

import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.deadline.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DeadlinePublisherTest {
    @Test void outageAndRecoveryDoNotChangeExecutionOrResendSentAlert(){
        JdbcDataSource ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new PlatformStore(ds,Duration.ZERO);db.initializeH2();db.createTenant("finance");db.createGroup("finance","batch");
        var policy=new DeadlinePolicy(DeadlinePolicy.Reference.SCHEDULED_TIME,10,DeadlinePolicy.AlertType.WEBHOOK,"https://example.org/alerts",null);
        db.createJob(new PlatformStore.Job("finance","report","batch","echo","hello",1,DispatchType.MQ,null,policy),"* * * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        String id=db.scheduler.trigger("finance.report").id();var sql=new JdbcTemplate(ds);
        sql.update("UPDATE executions SET deadline_at=0 WHERE id=?",id);
        assertEquals(1,new DeadlineMonitor(db.deadlines).tick(10));
        var calls=new AtomicInteger();
        var publisher=new AlertPublisher(db.deadlines,Map.of(DeadlinePolicy.AlertType.WEBHOOK,c->{
            assertEquals("https://example.org/alerts",c.destination());if(calls.incrementAndGet()==1)throw new AlertNotifier.DeliveryFailure("HTTP_503",true);
        }));
        assertEquals(0,publisher.tick(10));sql.update("UPDATE deadline_alerts SET available_at=0 WHERE id=?",id);
        assertEquals(1,publisher.tick(10));assertEquals(0,publisher.tick(10));assertEquals(2,calls.get());
        assertEquals("PENDING",db.execution(id).orElseThrow().status());
        assertEquals("SENT",db.deadlines.alerts("finance","report",10).getFirst().deliveryStatus());
    }
}
