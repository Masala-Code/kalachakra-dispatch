package io.kalachakra.dispatch.runtime.publishing;

import io.kalachakra.dispatch.domain.DispatchType;
import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.persistence.PlatformStore.Completion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.time.Duration;

/** One bounded HTTP dispatch cycle; never runs on the scheduler or MQ publisher thread. */
public final class HttpDispatcher {
    private static final Logger LOG=LoggerFactory.getLogger(HttpDispatcher.class);
    // Longer than the maximum HTTP request timeout, leaving time to commit the outcome.
    private static final Duration LEASE=Duration.ofSeconds(90);
    private final PlatformStore db;
    private final HttpTransport transport;
    public HttpDispatcher(PlatformStore db,HttpTransport transport){this.db=db;this.transport=transport;}
    public record Result(int handled,int expired){}
    public Result tick(int limit)throws InterruptedException{
        if(limit<1||limit>1000)throw new IllegalArgumentException("limit 1..1000");
        int expired=db.recoverHttpCallbacks(limit),handled=0;
        for(String id:db.outboxDue(limit,DispatchType.HTTP)){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            var claim=db.claimHttp(id,LEASE);
            if(claim.isEmpty())continue;
            var c=claim.get();var e=c.execution();var spec=e.http();
            boolean retryAllowed=spec.idempotent()&&e.attempts()<e.maxAttempts();
            int code;
            try{
                code=transport.invoke(e.scheduleId().substring(0,e.scheduleId().indexOf('.')),spec,e.payload(),e.id(),e.token(),e.attempts());
            }catch(IllegalArgumentException ex){
                finish(c,Completion.FAILED,"HTTP configuration rejected",false);handled++;continue;
            }catch(IOException ex){
                // Request may have reached the endpoint. Only explicitly idempotent jobs retry.
                finish(c,retryAllowed?Completion.RETRY:Completion.FAILED,"HTTP transport error; outcome unknown ("+ex.getClass().getSimpleName()+")",false);
                handled++;continue;
            }catch(InterruptedException ex){
                // Leave the durable claim for restart recovery; remote outcome is unknown.
                Thread.currentThread().interrupt();throw ex;
            }
            if(code==202){
                if(spec.callbackTimeoutSeconds()>0){
                    if(db.acceptHttp(c))LOG.info("http_accepted executionId={} attempt={}",e.id(),e.attempts());
                    else LOG.warn("http_accept_claim_lost executionId={} attempt={}",e.id(),e.attempts());
                }else finish(c,Completion.FAILED,"HTTP 202 accepted; completion unconfirmed (callback not configured)",true);
            }else if(code>=200&&code<300)finish(c,Completion.SUCCEEDED,"HTTP "+code,true);
            else {
                boolean retry=retryAllowed&&(code==408||code==429||code>=500&&code<=599);
                finish(c,retry?Completion.RETRY:Completion.FAILED,"HTTP "+code,true);
            }
            handled++;
        }
        return new Result(handled,expired);
    }
    private void finish(PlatformStore.HttpClaim claim,Completion outcome,String result,boolean response){
        var e=claim.execution();
        if(db.completeHttp(claim,outcome,result,response))
            LOG.info("http_execution_outcome executionId={} attempt={} outcome={}",e.id(),e.attempts(),outcome);
        else LOG.warn("http_execution_claim_lost executionId={} attempt={}",e.id(),e.attempts());
    }
}
