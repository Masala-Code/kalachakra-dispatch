package io.kalachakra.dispatch.app.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.domain.DispatchType;
import io.kalachakra.dispatch.transport.ExecutionGateway;


import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tenants/{tenant}/executions")
public class ExecutionApi {
    private static final Logger LOG=LoggerFactory.getLogger(ExecutionApi.class);
    private final PlatformStore db;
    private final Map<String,String> tokens;
    public ExecutionApi(PlatformStore db,Environment environment){
        this.db=db;tokens=Binder.get(environment).bind("kalachakra.executor-tokens",Bindable.mapOf(String.class,String.class)).orElse(Map.of());
        tokens.forEach((k,v)->{PlatformStore.identifier(k);if(v==null||v.length()<32)throw new IllegalArgumentException("Executor tokens need at least 32 characters");});
    }
    private void authorize(String tenant,String auth){
        var token=tokens.get(tenant);
        if(token==null||auth==null||!MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),auth.getBytes(StandardCharsets.UTF_8)))
            {LOG.warn("executor_authentication_rejected");throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);}
    }
    private PlatformStore.Execution owned(String tenant,String id){
        var e=db.execution(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        if(!e.scheduleId().startsWith(PlatformStore.identifier(tenant)+"."))throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return e;
    }
    private static Duration lease(long seconds){if(seconds<3||seconds>3600)throw new IllegalArgumentException("Lease 3..3600 seconds");return Duration.ofSeconds(seconds);}
    record ClaimRequest(String groupId,String token,long leaseSeconds){}
    record RenewRequest(String token,long leaseSeconds){}
    record CompletionRequest(String token,int attempt,PlatformStore.Completion outcome,String result){}
    record HeartbeatRequest(String workerId,String groupId){}
    @PostMapping("/{id}/claim")
    public ExecutionGateway.Claim claim(@PathVariable String tenant,@PathVariable String id,@RequestHeader(value="Authorization",required=false) String auth,@RequestBody ClaimRequest req){
        authorize(tenant,auth);
        var e=owned(tenant,id);var queue=PlatformStore.queue(tenant,req.groupId());
        if(e.dispatchType()!=DispatchType.MQ||!queue.equals(e.queue())){LOG.warn("executor_route_rejected executionId={} requestedQueue={}",e.id(),queue);return decision(ExecutionGateway.Decision.REJECTED,id);}
        var claim=db.claimExecution(id,queue,lease(req.leaseSeconds()),req.token());
        if(claim.isPresent()){
            var x=claim.get();return new ExecutionGateway.Claim(ExecutionGateway.Decision.CLAIMED,id,x.scheduleId(),x.handler(),x.payload(),x.maxAttempts(),x.attempts(),x.token());
        }
        var current=owned(tenant,id);
        if(Set.of("SUCCEEDED","FAILED","SKIPPED").contains(current.status()))
            return new ExecutionGateway.Claim(ExecutionGateway.Decision.TERMINAL,id,null,null,null,0,0,null,current.status());
        return decision(ExecutionGateway.Decision.BUSY,id);
    }
    private static ExecutionGateway.Claim decision(ExecutionGateway.Decision d,String id){return new ExecutionGateway.Claim(d,id,null,null,null,0,0,null);}
    @PostMapping("/{id}/renew")
    public ResponseEntity<Void> renew(@PathVariable String tenant,@PathVariable String id,@RequestHeader(value="Authorization",required=false) String auth,@RequestBody RenewRequest req){
        authorize(tenant,auth);var e=owned(tenant,id);
        if(e.dispatchType()!=DispatchType.MQ||req.token()==null||!req.token().equals(e.token())||!db.renew(e,lease(req.leaseSeconds()))){LOG.debug("executor_renewal_rejected executionId={}",e.id());return ResponseEntity.status(409).build();}
        return ResponseEntity.noContent().build();
    }
    @PostMapping("/{id}/complete")
    public ResponseEntity<Void> complete(@PathVariable String tenant,@PathVariable String id,@RequestHeader(value="Authorization",required=false) String auth,@RequestBody CompletionRequest req){
        authorize(tenant,auth);var e=owned(tenant,id);
        boolean accepted=e.dispatchType()==DispatchType.HTTP?db.completeHttpCallback(id,req.token(),req.attempt(),req.outcome(),req.result()):db.complete(id,req.token(),req.attempt(),req.outcome(),req.result());
        if(!accepted)LOG.warn("executor_completion_rejected executionId={} attempt={}",id,req.attempt());
        return accepted?ResponseEntity.noContent().build():ResponseEntity.status(409).build();
    }
    @PostMapping("/heartbeat")
    public ResponseEntity<Void> heartbeat(@PathVariable String tenant,@RequestHeader(value="Authorization",required=false) String auth,@RequestBody HeartbeatRequest req){
        authorize(tenant,auth);String queue=PlatformStore.queue(tenant,req.groupId());
        if(db.groups(tenant).stream().noneMatch(g->g.queueName().equals(queue)))throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        db.heartbeat(PlatformStore.identifier(req.workerId()),queue);return ResponseEntity.noContent().build();
    }
    @ExceptionHandler({IllegalArgumentException.class,NullPointerException.class})
    public ResponseEntity<Void> invalid(){LOG.debug("executor_request_invalid");return ResponseEntity.badRequest().build();}
}
