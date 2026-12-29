package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import org.springframework.dao.DataIntegrityViolationException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class SpringJdbcTransactionTest {
    private JdbcDataSource source() {
        var ds=new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        return ds;
    }
    @Test void missingExecutionGroupRollsBackJobAndSchedule() {
        var db=new PlatformStore(source(),Duration.ZERO);db.initializeH2();
        db.createTenant("finance");
        assertThrows(DataIntegrityViolationException.class,() ->
            db.createJob(new PlatformStore.Job("finance","report","missing","echo","payload",2),
                "0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1));
        assertTrue(db.schedules.get("finance.report").isEmpty());
        assertTrue(db.jobs("finance").isEmpty());
    }
    @Test void insertHookFailureRollsBackSchedule() {
        var db=new JdbcStore(source());db.initialize();
        var schedule=new Schedule("finance.report","0 9 * * *",ZoneOffset.UTC,
            Schedule.MisfirePolicy.FIRE_ONCE,1,false,Instant.parse("2027-01-01T09:00:00Z"),0);
        assertThrows(IllegalStateException.class,() -> db.insert(schedule,s -> {
            throw new IllegalStateException("Hook failed");
        }));
        assertTrue(db.get(schedule.id()).isEmpty());
    }
    @Test void separateStoresCannotBothAcquireTheSameOutbox() throws Exception {
        var ds=source();
        var first=new PlatformStore(ds,Duration.ZERO);
        var second=new PlatformStore(ds,Duration.ZERO);
        first.initializeH2();
        first.createTenant("finance");first.createGroup("finance","linux");
        var job=first.createJob(new PlatformStore.Job("finance","report","linux","echo","payload",2),
            "0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        var fire=first.scheduler.trigger(job.id());
        try(var threads=Executors.newFixedThreadPool(2)){
            var barrier=new CyclicBarrier(2);
            var a=threads.submit(() -> {barrier.await();return first.claimOutbox(fire.id(),Duration.ofMinutes(1));});
            var b=threads.submit(() -> {barrier.await();return second.claimOutbox(fire.id(),Duration.ofMinutes(1));});
            var x=a.get(10,TimeUnit.SECONDS);var y=b.get(10,TimeUnit.SECONDS);
            assertNotEquals(x.isPresent(),y.isPresent());
            var winner=x.orElseGet(y::orElseThrow);
            assertTrue(second.published(winner));
            assertEquals(0L,first.pendingOutbox());
        }
    }
}
