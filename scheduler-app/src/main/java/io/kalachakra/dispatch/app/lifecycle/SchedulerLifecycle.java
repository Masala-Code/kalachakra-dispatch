package io.kalachakra.dispatch.app.lifecycle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.scheduling.SchedulerCycle;
import io.micrometer.core.instrument.*;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import java.util.concurrent.atomic.AtomicLong;
@Component
@ConditionalOnProperty(name="kalachakra.scheduler-enabled",havingValue="true")
public final class SchedulerLifecycle {
    private static final Logger LOG=LoggerFactory.getLogger(SchedulerLifecycle.class);
    private RuntimeTask task;
    @Bean ApplicationRunner schedulerRunner(PlatformStore db,MeterRegistry meters,@Value("${kalachakra.batch-size}") int batch,@Value("${kalachakra.poll-ms}") long poll){
        var latest=new AtomicLong(0);Gauge.builder("kalachakra.scheduler.last.success.epoch.seconds",latest,AtomicLong::get).register(meters);
        var cycle=new SchedulerCycle(db);
        return args->{if(batch<1||batch>1000)throw new IllegalArgumentException("Batch 1..1000");LOG.info("scheduler_role_enabled batchSize={} pollMs={}",batch,poll);task=new RuntimeTask("schedule",meters,()->{
            meters.counter("kalachakra.fires").increment(cycle.tick(batch));latest.set(System.currentTimeMillis()/1000);
        },poll);};
    }
    @PreDestroy void stop(){if(task!=null)task.close();}
}
