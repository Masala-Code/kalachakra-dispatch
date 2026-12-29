package io.kalachakra.dispatch.app.lifecycle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.publishing.OutboxPublisher;
import io.kalachakra.dispatch.transport.Broker;
import io.kalachakra.dispatch.transport.RabbitBroker;

import io.micrometer.core.instrument.*;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Bean;
import java.time.Duration;
@Component
@ConditionalOnProperty(name="kalachakra.publisher-enabled",havingValue="true")
public final class OutboxPublisherLifecycle {
    private static final Logger LOG=LoggerFactory.getLogger(OutboxPublisherLifecycle.class);
    private RuntimeTask task;private Broker broker;
    @Bean ApplicationRunner publisherRunner(PlatformStore db,MeterRegistry meters,@Value("${kalachakra.batch-size}") int batch,@Value("${kalachakra.poll-ms}") long poll,@Value("${kalachakra.amqp-uri}") String uri,@Value("${kalachakra.quorum}") boolean quorum){
        return args->{if(batch<1||batch>1000)throw new IllegalArgumentException("Batch 1..1000");LOG.info("publisher_role_enabled batchSize={} pollMs={} quorum={}",batch,poll,quorum);broker=new RabbitBroker(uri,quorum);var publisher=new OutboxPublisher(db,broker,Duration.ofSeconds(60));
            task=new RuntimeTask("publish",meters,()->{var r=publisher.tick(batch);meters.counter("kalachakra.published").increment(r.published());meters.counter("kalachakra.publish.failures").increment(r.failed());},poll);};
    }
    @PreDestroy void stop()throws Exception{if(task!=null)task.close();if(broker!=null)broker.close();}
}
