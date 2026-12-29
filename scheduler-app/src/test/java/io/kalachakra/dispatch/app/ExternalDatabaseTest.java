package io.kalachakra.dispatch.app;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.domain.Schedule;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;

class ExternalDatabaseTest {
    @Test @EnabledIfEnvironmentVariable(named="NATIVECRON_TEST_JDBC_URL",matches=".+")
    void migratedExternalSchema()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("NATIVECRON_TEST_JDBC_URL"),System.getenv("NATIVECRON_TEST_DB_USER"),System.getenv("NATIVECRON_TEST_DB_PASSWORD"));
        var db=new PlatformStore(ds,Duration.ofSeconds(30));
        String tenant="test-"+UUID.randomUUID();
        db.createTenant(tenant);db.createGroup(tenant,"group");
        var schedule=db.createJob(new PlatformStore.Job(tenant,"job","group","noop","{}",2),"0 9 * * MON-FRI",ZoneId.of("Asia/Kolkata"),Schedule.MisfirePolicy.SKIP,1);
        var fire=db.scheduler.trigger(schedule.id());
        assertEquals("PENDING",db.execution(fire.id()).orElseThrow().status());
        assertTrue(db.outboxDue(10000).contains(fire.id()));
    }
}
