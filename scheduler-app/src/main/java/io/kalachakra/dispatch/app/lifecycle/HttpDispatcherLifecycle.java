package io.kalachakra.dispatch.app.lifecycle;

import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.publishing.HttpDispatcher;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;

@Component
@ConditionalOnProperty(name="kalachakra.http-dispatch-enabled",havingValue="true")
public final class HttpDispatcherLifecycle {
    private final List<RuntimeTask> tasks=new ArrayList<>();
    @Bean ApplicationRunner httpDispatcherRunner(PlatformStore db,MeterRegistry meters,Environment env,
        @Value("${kalachakra.http-allowed-origins}") String origins,
        @Value("${kalachakra.http-dispatch-workers}") int workers,
        @Value("${kalachakra.http-dispatch-poll-ms}") long poll){
        return args->{
            if(workers<1||workers>16)throw new IllegalArgumentException("HTTP dispatch workers 1..16");
            var transport=new HttpTransport(origins,(tenant,ref)->env.getProperty("kalachakra.http-auth."+tenant+"."+ref));
            var dispatcher=new HttpDispatcher(db,transport);
            // Each worker claims at most one request per cycle; no unbounded local backlog.
            for(int i=0;i<workers;i++)tasks.add(new RuntimeTask("http-dispatch-"+i,meters,()->{
                var result=dispatcher.tick(1);
                meters.counter("kalachakra.http.handled").increment(result.handled());
                meters.counter("kalachakra.http.callback.expired").increment(result.expired());
            },poll));
        };
    }
    @PreDestroy void stop(){tasks.parallelStream().forEach(RuntimeTask::close);}
}
