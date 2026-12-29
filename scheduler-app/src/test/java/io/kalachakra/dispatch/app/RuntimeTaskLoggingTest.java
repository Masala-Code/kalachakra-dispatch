package io.kalachakra.dispatch.app;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.kalachakra.dispatch.app.lifecycle.RuntimeTask;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeTaskLoggingTest {
    @Test void repeatedFailuresCountedButWarningThrottledAndRecoveryLogged()throws Exception{
        var logger=(Logger)LoggerFactory.getLogger(RuntimeTask.class);
        var recovery=new CountDownLatch(1);
        var appender=new ListAppender<ILoggingEvent>(){
            @Override protected void append(ILoggingEvent event){
                super.append(event);
                if(event.getFormattedMessage().startsWith("runtime_recovered"))recovery.countDown();
            }
        };
        appender.start();logger.addAppender(appender);
        var calls=new AtomicInteger();
        var meters=new SimpleMeterRegistry();
        try{
            try(var task=new RuntimeTask("logging-test",meters,()->{
                if(calls.incrementAndGet()<=3)throw new IllegalStateException("SECRET_MESSAGE");
            },100)){
                assertTrue(recovery.await(5,TimeUnit.SECONDS));
                assertEquals(3.0,meters.counter("kalachakra.loop.errors","role","logging-test").count());
            }
            assertEquals(1,appender.list.stream().filter(e->e.getFormattedMessage().startsWith("runtime_cycle_failed")).count());
            assertTrue(appender.list.stream().anyMatch(e->e.getFormattedMessage().contains("consecutiveFailures=3")));
            assertTrue(appender.list.stream().noneMatch(e->e.getFormattedMessage().contains("SECRET_MESSAGE")));
        }finally{meters.close();logger.detachAppender(appender);appender.stop();}
    }
}
