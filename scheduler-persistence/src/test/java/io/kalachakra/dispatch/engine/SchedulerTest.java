package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.cron.CronEngine;
import io.kalachakra.dispatch.domain.Fire;
import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.kalachakra.dispatch.domain.Schedule.MisfirePolicy.*;

class SchedulerTest {
    static final Instant BASE=Instant.parse("2026-01-01T00:00:00Z");
    static final ZoneId UTC=ZoneOffset.UTC;
    JdbcStore store()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();return db;
    }
    Schedule seed(JdbcStore db,String id,Schedule.MisfirePolicy p,int limit)throws Exception{
        var x=new Schedule(id,"* * * * *",UTC,p,limit,false,BASE,0);db.insert(x);return x;
    }
    @Test void cronFiveFieldsAndValidation(){
        var c=new CronEngine();
        assertEquals(BASE.plusSeconds(300),c.next("*/5 * * * *",UTC,BASE));
        assertThrows(IllegalArgumentException.class,()->c.validate("0 0 9 ? * MON"));
        assertThrows(IllegalArgumentException.class,()->c.validate("60 * * * *"));
        assertThrows(IllegalArgumentException.class,()->c.validate("0 0 L * *"));
        assertThrows(IllegalArgumentException.class,()->c.next("0 0 31 2 *",UTC,BASE));
    }
    @Test void unixOrAndSunday(){
        var c=new CronEngine();
        assertEquals(Instant.parse("2026-01-05T09:00:00Z"),c.next("0 9 1 * MON",UTC,Instant.parse("2026-01-01T10:00:00Z")));
        assertEquals(Instant.parse("2026-02-01T09:00:00Z"),c.next("0 9 1 * MON",UTC,Instant.parse("2026-01-26T10:00:00Z")));
        assertEquals(c.next("0 9 * * 0",UTC,BASE),c.next("0 9 * * 7",UTC,BASE));
    }
    @Test void dstGapAndOverlap(){
        var c=new CronEngine();var ny=ZoneId.of("America/New_York");
        assertEquals(Instant.parse("2026-03-09T06:30:00Z"),c.next("30 2 * * *",ny,Instant.parse("2026-03-08T00:00:00Z")));
        var first=c.next("30 1 * * *",ny,Instant.parse("2026-11-01T00:00:00Z"));
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"),first);
        assertEquals(Instant.parse("2026-11-02T06:30:00Z"),c.next("30 1 * * *",ny,first));
        assertEquals(Instant.parse("2026-11-02T06:30:00Z"),c.next("30 1 * * *",ny,Instant.parse("2026-11-01T06:10:00Z")));
    }
    @Test void zoneIndia(){
        assertEquals(Instant.parse("2026-01-01T03:30:00Z"),new CronEngine().next("0 9 * * *",ZoneId.of("Asia/Kolkata"),BASE));
    }
    @Test void twoNodesOneFire()throws Exception{
        var db=store();seed(db,"a",FIRE_ONCE,10);
        try(var pool=Executors.newFixedThreadPool(2)){
            var barrier=new CyclicBarrier(2);
            Callable<Integer> task=()->{barrier.await();return new Scheduler(db,Duration.ofSeconds(30)).tickAt(BASE,100);};
            var a=pool.submit(task);var b=pool.submit(task);
            assertEquals(1,a.get(5,TimeUnit.SECONDS)+b.get(5,TimeUnit.SECONDS));
        }
        assertEquals(1,db.fires("a").size());
        assertEquals(BASE.plusSeconds(60),db.get("a").orElseThrow().nextFire());
    }
    @Test void staleVersionCannotCommit()throws Exception{
        var db=store();var x=seed(db,"a",FIRE_ONCE,10);
        var y=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),false,BASE.plusSeconds(60),1);
        var f=new Fire("first","a",BASE,BASE,Fire.Kind.SCHEDULED);
        assertTrue(db.change(x,y,List.of(f)));
        assertFalse(db.change(x,y,List.of(new Fire("second","a",BASE,BASE,Fire.Kind.SCHEDULED))));
        assertEquals(1,db.fires("a").size());
    }
    @Test void rollbackKeepsNextFire()throws Exception{
        var db=store();var x=seed(db,"a",FIRE_ONCE,10);
        var y=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),10,false,BASE.plusSeconds(60),1);
        var f=new Fire("same","a",BASE,BASE,Fire.Kind.SCHEDULED);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.change(x,y,List.of(f,f)));
        assertEquals(x,db.get("a").orElseThrow());assertTrue(db.fires("a").isEmpty());
        assertEquals(1,new Scheduler(db,Duration.ZERO).tickAt(BASE,100));
    }
    @Test void misfires()throws Exception{
        var db=store();seed(db,"skip",SKIP,5);seed(db,"once",FIRE_ONCE,5);seed(db,"catch",CATCH_UP,3);
        var now=BASE.plusSeconds(600);
        assertEquals(4,new Scheduler(db,Duration.ofSeconds(30)).tickAt(now,100));
        assertEquals(0,db.fires("skip").size());assertEquals(1,db.fires("once").size());assertEquals(3,db.fires("catch").size());
        for(var x:db.list())assertEquals(now.plusSeconds(60),x.nextFire());
    }
    @Test void pauseResumeManual()throws Exception{
        var db=store();var s=new Scheduler(db,Duration.ofSeconds(30));
        var x=seed(db,"a",FIRE_ONCE,5);s.pause("a");
        assertEquals(0,s.tickAt(BASE.plusSeconds(600),100));
        assertEquals(Fire.Kind.MANUAL,s.trigger("a").kind());
        assertEquals(x.nextFire(),db.get("a").orElseThrow().nextFire());
        s.resume("a");assertFalse(db.get("a").orElseThrow().paused());
        assertTrue(db.get("a").orElseThrow().nextFire().isAfter(db.now()));
    }
    @Test void createAndUpdate()throws Exception{
        var db=store();var scheduler=new Scheduler(db,Duration.ofSeconds(30));
        var original=scheduler.create("report","0 9 * * MON-FRI",ZoneId.of("Asia/Kolkata"),SKIP,5);
        assertTrue(original.nextFire().isAfter(db.now()));
        scheduler.trigger("report");scheduler.pause("report");
        var revised=scheduler.update("report","*/5 * * * *",UTC,CATCH_UP,20);
        assertTrue(revised.paused());assertEquals(CATCH_UP,revised.policy());
        assertEquals("*/5 * * * *",revised.cron());assertEquals(1,db.fires("report").size());
    }
    @Test void filePersistence()throws Exception{
        var dir=java.nio.file.Files.createTempDirectory("cron-test");
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:"+dir.resolve("db"));
        var db=new JdbcStore(ds);db.initialize();seed(db,"a",FIRE_ONCE,5);
        new Scheduler(db,Duration.ZERO).tickAt(BASE,10);
        var ds2=new JdbcDataSource();ds2.setURL(ds.getURL());
        var reopened=new JdbcStore(ds2);
        assertEquals(1,reopened.fires("a").size());
        assertEquals(BASE.plusSeconds(60),reopened.get("a").orElseThrow().nextFire());
    }
}
