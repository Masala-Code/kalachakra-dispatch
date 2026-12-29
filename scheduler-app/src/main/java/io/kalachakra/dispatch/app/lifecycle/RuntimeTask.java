package io.kalachakra.dispatch.app.lifecycle;

import java.util.concurrent.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RuntimeTask implements AutoCloseable {
    private static final Logger LOG=LoggerFactory.getLogger(RuntimeTask.class);
    private static final long WARNING_INTERVAL_NANOS=TimeUnit.MINUTES.toNanos(1);
    public interface Action {void run()throws Exception;}
    private final ScheduledExecutorService thread;
    private final String role;
    // Owned by the runtime thread; metrics still count every failure.
    private long failures,lastWarningNanos;
    public RuntimeTask(String name,MeterRegistry meters,Action action,long delay){
        if(delay<100)throw new IllegalArgumentException("Poll interval >=100ms");
        role=name;
        thread=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,name));
        LOG.info("runtime_started role={} pollMs={}",role,delay);
        thread.scheduleWithFixedDelay(()->{
            try{
                action.run();
                if(failures>0){LOG.info("runtime_recovered role={} consecutiveFailures={}",role,failures);failures=0;}
            }catch(Exception e){
                meters.counter("kalachakra.loop.errors","role",role).increment();
                long now=System.nanoTime();
                if(++failures==1||now-lastWarningNanos>=WARNING_INTERVAL_NANOS){
                    LOG.warn("runtime_cycle_failed role={} consecutiveFailures={} errorType={}",role,failures,e.getClass().getSimpleName());
                    lastWarningNanos=now;
                }
            }
        },0,delay,TimeUnit.MILLISECONDS);
    }
    public void close(){
        thread.shutdown();
        try{
            if(!thread.awaitTermination(15,TimeUnit.SECONDS)){
                LOG.warn("runtime_shutdown_timeout role={}",role);thread.shutdownNow();
            }
        }catch(InterruptedException e){thread.shutdownNow();Thread.currentThread().interrupt();}
        LOG.info("runtime_shutdown_requested role={} terminated={}",role,thread.isTerminated());
    }
}
