package io.kalachakra.dispatch.executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.transport.Broker;
import io.kalachakra.dispatch.transport.ExecutionGateway;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Optional tenant-side reference executor; workers never access the scheduler database. */
public final class Worker implements AutoCloseable {
    private static final Logger LOG=LoggerFactory.getLogger(Worker.class);
    private final ExecutionGateway gateway;
    private final String queue;
    private final Map<String,JobHandler> handlers;
    private final Duration lease;
    private final ScheduledExecutorService renewer;
    private final String id=UUID.randomUUID().toString();

    public Worker(ExecutionGateway gateway,String queue,Map<String,JobHandler> handlers,Duration lease,int slots){
        if(lease.toSeconds()<3||lease.toSeconds()>3600||slots<1||slots>64)throw new IllegalArgumentException("Invalid lease or slots");
        this.gateway=gateway;this.queue=queue;this.handlers=Map.copyOf(handlers);this.lease=lease;
        renewer=Executors.newScheduledThreadPool(slots,r->{var t=new Thread(r,"execution-renewal");t.setDaemon(true);return t;});
    }
    public String id(){return id;}
    public String queue(){return queue;}
    public void heartbeat()throws Exception{gateway.heartbeat(id,queue);}
    public enum Outcome { EMPTY, COMPLETED, RETRY, DUPLICATE, REJECTED, BUSY }

    /** Invoked by the listener for each pushed delivery; all claim state is local to the callback. */
    public Outcome handle(Broker.Delivery delivery)throws Exception{
        String executionId=delivery.executionId();
        String logId=executionId!=null&&executionId.matches("[A-Za-z0-9_-]{1,64}")?executionId:"<invalid>";
        ExecutionGateway.Claim claim;
        try{claim=gateway.claim(delivery.executionId(),queue,UUID.randomUUID().toString(),lease.toSeconds());}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
        catch(Exception e){LOG.warn("execution_claim_unavailable executionId={} queue={} errorType={}",logId,queue,e.getClass().getSimpleName());delivery.defer();return Outcome.RETRY;}

        switch(claim.decision()){
            case TERMINAL -> {
                if("FAILED".equals(claim.terminalStatus()))delivery.deadLetter();else delivery.ack();
                LOG.debug("execution_terminal_redelivery executionId={} queue={} terminalStatus={}",logId,queue,claim.terminalStatus());return Outcome.DUPLICATE;
            }
            case REJECTED -> {LOG.warn("execution_claim_rejected executionId={} queue={}",logId,queue);delivery.deadLetter();return Outcome.REJECTED;}
            case BUSY -> {LOG.debug("execution_claim_busy executionId={} queue={}",logId,queue);delivery.defer();return Outcome.BUSY;}
            case CLAIMED -> {}
        }

        long start=System.nanoTime();
        LOG.debug("execution_started executionId={} scheduleId={} queue={} attempt={} workerId={}",logId,claim.scheduleId(),queue,claim.attempt(),id);
        AtomicBoolean lost=new AtomicBoolean(false);
        long interval=Math.max(1000,lease.toMillis()/3);
        var renewal=renewer.scheduleAtFixedRate(()->{
            try{if(!gateway.renew(claim.id(),claim.token(),lease.toSeconds())&&lost.compareAndSet(false,true))
                LOG.warn("execution_lease_lost executionId={} attempt={} reason=rejected",logId,claim.attempt());}
            catch(Exception ex){if(lost.compareAndSet(false,true))LOG.warn("execution_lease_lost executionId={} attempt={} errorType={}",logId,claim.attempt(),ex.getClass().getSimpleName());}
        },interval,interval,TimeUnit.MILLISECONDS);
        ExecutionGateway.Completion outcome;
        String result;
        try{
            try{
                var handler=handlers.get(claim.handler());
                if(handler==null)throw new IllegalArgumentException("Unregistered local handler");
                result=handler.execute(new JobHandler.Context(claim.id(),claim.scheduleId(),claim.payload(),claim.attempt()));
                outcome=ExecutionGateway.Completion.SUCCEEDED;
            }catch(InterruptedException err){
                LOG.warn("execution_interrupted executionId={} attempt={}",logId,claim.attempt());Thread.currentThread().interrupt();throw err;
            }catch(Exception err){
                LOG.warn("execution_handler_failed executionId={} attempt={} errorType={}",logId,claim.attempt(),err.getClass().getSimpleName());
                result=err.getClass().getSimpleName();
                outcome=claim.attempt()<claim.maxAttempts()?ExecutionGateway.Completion.RETRY:ExecutionGateway.Completion.FAILED;
            }
            boolean committed;
            try{committed=!lost.get()&&gateway.complete(claim.id(),claim.token(),claim.attempt(),outcome,result);}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
            catch(Exception e){LOG.warn("execution_completion_unavailable executionId={} attempt={} errorType={}",logId,claim.attempt(),e.getClass().getSimpleName());committed=false;}
            if(!committed){LOG.warn("execution_completion_unconfirmed executionId={} attempt={} leaseLost={}",logId,claim.attempt(),lost.get());delivery.defer();return Outcome.RETRY;}
        }finally{renewal.cancel(false);}

        LOG.info("execution_outcome_committed executionId={} scheduleId={} queue={} attempt={} outcome={} elapsedMs={}",logId,claim.scheduleId(),queue,claim.attempt(),outcome,(System.nanoTime()-start)/1_000_000);
        switch(outcome){
            case RETRY -> {delivery.defer();return Outcome.RETRY;}
            case FAILED -> delivery.deadLetter();
            case SUCCEEDED -> delivery.ack();
        }
        return Outcome.COMPLETED;
    }
    @Override public void close(){renewer.shutdownNow();}
}
