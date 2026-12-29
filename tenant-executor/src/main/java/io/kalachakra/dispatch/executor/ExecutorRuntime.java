package io.kalachakra.dispatch.executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.transport.RabbitBroker;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.Path;

/** Reference tenant executor, independently deployed. Spring AMQP, no database access. */
public final class ExecutorRuntime {
    private static final Logger LOG=LoggerFactory.getLogger(ExecutorRuntime.class);
    record CommandSpec(List<String> argv,long timeoutSeconds){}
    private static String required(String name){var value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalArgumentException("Missing "+name);return value;}
    public static void main(String[] args)throws Exception{
        var gateway=new HttpExecutionGateway(required("EXECUTION_API_URL"),required("TENANT_ID"),required("EXECUTOR_TOKEN"));
        var queue=required("EXECUTOR_QUEUE");int slots=Integer.parseInt(System.getenv().getOrDefault("EXECUTOR_SLOTS","2"));
        if(slots<1||slots>64)throw new IllegalArgumentException("Executor slots 1..64");
        var handlers=new HashMap<String,JobHandler>();handlers.put("noop",c->"OK");handlers.put("echo",JobHandler.Context::payload);
        var config=System.getenv("EXECUTOR_COMMAND_FILE");
        if(config!=null){
            var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
            var specs=mapper.readValue(Path.of(config).toFile(),mapper.getTypeFactory().constructMapType(HashMap.class,String.class,CommandSpec.class));
            @SuppressWarnings("unchecked") Map<String,CommandSpec> commands=(Map<String,CommandSpec>)specs;
            commands.forEach((key,value)->{if(handlers.containsKey(key))throw new IllegalArgumentException("Duplicate handler");handlers.put(key,new CommandJobHandler(value.argv(),Duration.ofSeconds(value.timeoutSeconds())));});
        }
        var delay=Duration.ofSeconds(Long.parseLong(System.getenv().getOrDefault("EXECUTOR_RETRY_DELAY_SECONDS","5")));
        if(delay.compareTo(Duration.ofSeconds(1))<0||delay.compareTo(Duration.ofHours(24))>0)
            throw new IllegalArgumentException("Retry delay 1..86400 seconds");
        var closed=new CountDownLatch(1);
        try(var worker=new Worker(gateway,queue,handlers,Duration.ofSeconds(60),slots);
            var broker=new RabbitBroker(required("AMQP_URI"),Boolean.parseBoolean(System.getenv().getOrDefault("RABBIT_QUORUM","true")));
            var heartbeats=Executors.newSingleThreadScheduledExecutor()){
            // Spring recovers established listeners. Initial invalid topology/configuration fails fast.
            broker.listen(queue,slots,delay,worker::handle);
            LOG.info("executor_started workerId={} queue={} slots={} retryDelayMs={} handlers={}",worker.id(),queue,slots,delay.toMillis(),handlers.size());
            var heartbeatFailed=new java.util.concurrent.atomic.AtomicBoolean();
            heartbeats.scheduleWithFixedDelay(()->{
                try{worker.heartbeat();if(heartbeatFailed.getAndSet(false))LOG.info("executor_heartbeat_recovered workerId={} queue={}",worker.id(),queue);}
                catch(Exception e){if(!heartbeatFailed.getAndSet(true))LOG.warn("executor_heartbeat_failed workerId={} queue={} errorType={}",worker.id(),queue,e.getClass().getSimpleName());}
            },0,5,TimeUnit.SECONDS);
            var stop=new CountDownLatch(1);
            var hook=new Thread(()->{
                LOG.info("executor_shutdown_requested workerId={} queue={}",worker.id(),queue);
                stop.countDown();
                try{closed.await(40,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            },"executor-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            try{stop.await();}finally{
                heartbeats.shutdownNow();
            }
        }finally{closed.countDown();LOG.info("executor_stopped");}
    }
}
