package io.kalachakra.dispatch.app.metrics;

import io.kalachakra.dispatch.app.lifecycle.RuntimeTask;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.micrometer.core.instrument.*;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
@Component
public final class SchedulerMetrics {
    private RuntimeTask backlog,expiry;
    @Bean ApplicationRunner metricsRunner(PlatformStore db,MeterRegistry meters){
        var a=new AtomicLong(-1);var b=new AtomicLong(-1);
        Gauge.builder("kalachakra.outbox.pending",a,AtomicLong::get).register(meters);
        Gauge.builder("kalachakra.calendars.expiring.assigned",b,AtomicLong::get).register(meters);
        return args->{backlog=new RuntimeTask("backlog",meters,()->a.set(db.pendingOutbox()),5000);
            expiry=new RuntimeTask("calendar-expiry",meters,()->b.set(db.schedules.expiringAssignedCalendars(db.schedules.now().atOffset(ZoneOffset.UTC).toLocalDate().plusDays(30))),60000);};
    }
    @PreDestroy void stop(){if(backlog!=null)backlog.close();if(expiry!=null)expiry.close();}
}
