package io.kalachakra.dispatch.app.api;

import io.kalachakra.dispatch.domain.EventReceipt;
import io.kalachakra.dispatch.persistence.PlatformStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Tenant-scoped notification ingress; independent of the scheduler and both dispatch loops. */
@RestController
@RequestMapping("/api/tenants/{tenant}/events")
public class EventApi {
    private static final Logger LOG=LoggerFactory.getLogger(EventApi.class);
    private final PlatformStore db;
    private final Map<String,String> tokens;
    public EventApi(PlatformStore db,Environment environment){
        this.db=db;
        tokens=Binder.get(environment).bind("kalachakra.event-tokens",Bindable.mapOf(String.class,String.class)).orElse(Map.of());
        tokens.forEach((tenant,token)->{PlatformStore.identifier(tenant);if(token==null||token.length()<32)throw new IllegalArgumentException("Event tokens need at least 32 characters");});
    }
    private void authorize(String tenant,String auth){
        var token=tokens.get(tenant);
        if(token==null||auth==null||!MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),auth.getBytes(StandardCharsets.UTF_8))){
            LOG.warn("event_authentication_rejected");throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }
    record EventRequest(String eventId,String eventName,String source){}
    @PostMapping @ResponseStatus(HttpStatus.ACCEPTED)
    public PlatformStore.EventResult submit(@PathVariable("tenant") String tenant,
        @RequestHeader(value="Authorization",required=false) String auth,@RequestBody EventRequest request){
        authorize(tenant,auth);return db.submitEvent(tenant,request.eventId(),request.eventName(),request.source());
    }
    @GetMapping
    public List<EventReceipt> list(@PathVariable("tenant") String tenant,
        @RequestHeader(value="Authorization",required=false) String auth,@RequestParam(name="limit",defaultValue="100") int limit){
        authorize(tenant,auth);return db.events(tenant,limit);
    }
    @GetMapping("/{eventId}")
    public PlatformStore.EventDetails get(@PathVariable("tenant") String tenant,@PathVariable("eventId") String eventId,
        @RequestHeader(value="Authorization",required=false) String auth){
        authorize(tenant,auth);return db.event(tenant,eventId);
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,String>> invalid(){return response(400,"Invalid event request or fan-out limit exceeded");}
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String,String>> missing(){return response(404,"Not found");}
    @ExceptionHandler(ConcurrentModificationException.class)
    public ResponseEntity<Map<String,String>> conflict(){return response(409,"Event ID conflict or concurrent schedule change; retry only with identical event");}
    @ExceptionHandler({DataAccessException.class,TransactionException.class})
    public ResponseEntity<Map<String,String>> database(RuntimeException exception){
        LOG.error("event_database_failure errorType={}",exception.getClass().getSimpleName());return response(503,"Database error; retry the same event ID");
    }
    private ResponseEntity<Map<String,String>> response(int status,String message){return ResponseEntity.status(status).body(Map.of("error",message));}
}
