package io.kalachakra.dispatch.runtime.publishing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.transport.Broker;
import java.time.Duration;

public final class OutboxPublisher {
    private static final Logger LOG=LoggerFactory.getLogger(OutboxPublisher.class);
    private final PlatformStore db;
    private final Broker broker;
    private final Duration lease;
    public OutboxPublisher(PlatformStore db,Broker broker,Duration lease){
        if(lease.compareTo(Duration.ofSeconds(15))<0)throw new IllegalArgumentException("Publisher lease must be >=15 seconds");
        this.db=db;this.broker=broker;this.lease=lease;
    }
    public record Result(int published,int failed){}
    public Result tick(int limit){
        if(limit<1||limit>1000)throw new IllegalArgumentException("limit 1..1000");
        long start=System.nanoTime();
        int sent=0,failed=0;
        for(String id:db.outboxDue(limit)){
            var claimed=db.claimOutbox(id,lease);
            if(claimed.isEmpty())continue;
            var event=claimed.get();
            try{broker.publish(event.queue(),event.id());}
            catch(Exception e){
                db.retryOutbox(event);failed++;
                if(event.attempts()==1||event.attempts()%10==0)LOG.warn("outbox_publish_retry executionId={} queue={} attempt={} errorType={}",event.id(),event.queue(),event.attempts(),e.getClass().getSimpleName());
                else LOG.debug("outbox_publish_retry executionId={} queue={} attempt={} errorType={}",event.id(),event.queue(),event.attempts(),e.getClass().getSimpleName());
                continue;
            }
            // A crash after confirmation but before this update causes redelivery; execution IDs deduplicate.
            if(db.published(event)){
                sent++;LOG.debug("outbox_sent executionId={} queue={} attempt={}",event.id(),event.queue(),event.attempts());
            }else LOG.warn("outbox_confirmed_but_claim_lost executionId={} queue={} attempt={}",event.id(),event.queue(),event.attempts());
        }
        if(sent>0)LOG.info("outbox_cycle_completed published={} failed={} elapsedMs={}",sent,failed,(System.nanoTime()-start)/1_000_000);
        else if(failed>0)LOG.debug("outbox_cycle_completed published=0 failed={} elapsedMs={}",failed,(System.nanoTime()-start)/1_000_000);
        return new Result(sent,failed);
    }
}
