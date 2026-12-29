package io.kalachakra.dispatch.runtime;

import io.kalachakra.dispatch.transport.RabbitBroker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.rabbitmq.client.ConnectionFactory;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class RabbitLiveTest {
    @Test @EnabledIfEnvironmentVariable(named="NATIVECRON_TEST_AMQP_URI",matches=".+")
    void mandatoryReturnFailsPublicationAndNextAttemptRepairsRoute()throws Exception{
        String uri=System.getenv("NATIVECRON_TEST_AMQP_URI"),queue="kalachakra.test."+UUID.randomUUID();
        boolean quorum=Boolean.parseBoolean(System.getenv().getOrDefault("RABBIT_QUORUM","true"));
        var factory=new ConnectionFactory();factory.setUri(uri);
        try(var publisher=new RabbitBroker(uri,quorum);var c=factory.newConnection();var ch=c.createChannel()){
            publisher.publish(queue,"first");
            assertNotNull(ch.basicGet(queue,true));
            ch.queueDelete(queue); // route cache now stale, broker must return the publication
            assertThrows(IllegalStateException.class,()->publisher.publish(queue,"unroutable"));
            publisher.publish(queue,"recovered");
            assertEquals("recovered",ch.basicGet(queue,true).getProps().getMessageId());
        }finally{
            try(var c=factory.newConnection();var ch=c.createChannel()){ch.queueDelete(queue);ch.queueDelete(queue+".dlq");}
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="NATIVECRON_TEST_AMQP_URI",matches=".+")
    void pushDeliveryConfirmedRetryAndDeadLetter()throws Exception{
        String uri=System.getenv("NATIVECRON_TEST_AMQP_URI"),queue="kalachakra.test."+UUID.randomUUID();
        boolean quorum=Boolean.parseBoolean(System.getenv().getOrDefault("RABBIT_QUORUM","true"));
        var visits=new AtomicInteger();
        var first=new CompletableFuture<Long>();
        var second=new CompletableFuture<Long>();
        var third=new CompletableFuture<String>();
        try(var publisher=new RabbitBroker(uri,quorum);var listener=new RabbitBroker(uri,quorum)){
            listener.listen(queue,1,Duration.ofSeconds(2),delivery->{
                int visit=visits.incrementAndGet();
                if(visit==1){delivery.defer();first.complete(System.nanoTime());}
                else if(visit==2){second.complete(System.nanoTime()); /* close returns unacked delivery */}
                else if(visit==3){delivery.deadLetter();third.complete(delivery.executionId());}
                else delivery.ack();
            });
            publisher.publish(queue,"test-execution");
            assertEquals("test-execution",third.get(30,TimeUnit.SECONDS));
            assertTrue(second.get()-first.get()>=TimeUnit.MILLISECONDS.toNanos(1500));
            var factory=new ConnectionFactory();factory.setUri(uri);
            try(var c=factory.newConnection();var ch=c.createChannel()){
                var msg=ch.basicGet(queue+".dlq",true);
                assertNotNull(msg);assertEquals("test-execution",msg.getProps().getMessageId());
                assertNull(ch.basicGet(queue+".dlq",true));
            }
        }finally{
            var factory=new ConnectionFactory();factory.setUri(uri);
            try(var c=factory.newConnection();var ch=c.createChannel()){
                ch.queueDelete(queue);ch.queueDelete(queue+".retry");ch.queueDelete(queue+".dlq");
            }
        }
    }
}
