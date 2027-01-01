package io.kalachakra.dispatch.app.lifecycle;

import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.deadline.DeadlineMonitor;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="kalachakra.deadline-monitor-enabled",havingValue="true")
public final class DeadlineMonitorLifecycle {
    private RuntimeTask task;
    @Bean ApplicationRunner deadlineMonitorRunner(PlatformStore db,MeterRegistry meters,
        @Value("${kalachakra.deadline-batch-size}") int batch,@Value("${kalachakra.deadline-poll-ms}") long poll){
        return args->{
            if(batch<1||batch>1000)throw new IllegalArgumentException("Deadline batch 1..1000");
            var monitor=new DeadlineMonitor(db.deadlines);
            task=new RuntimeTask("deadline-monitor",meters,()->meters.counter("kalachakra.deadline.breaches").increment(monitor.tick(batch)),poll);
        };
    }
    @PreDestroy void stop(){if(task!=null)task.close();}
}
