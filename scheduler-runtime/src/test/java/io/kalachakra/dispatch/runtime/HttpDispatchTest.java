package io.kalachakra.dispatch.runtime;

import com.sun.net.httpserver.HttpServer;
import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.publishing.HttpDispatcher;
import io.kalachakra.dispatch.runtime.publishing.OutboxPublisher;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpDispatchTest {
    JdbcDataSource ds;
    PlatformStore db;
    HttpServer server;
    String origin;
    AtomicInteger calls=new AtomicInteger(),response=new AtomicInteger(200);
    AtomicReference<String> observedId=new AtomicReference<>(),observedToken=new AtomicReference<>(),observedAuth=new AtomicReference<>();
    @BeforeEach void init()throws Exception{
        ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        db=new PlatformStore(ds,Duration.ofSeconds(30));db.initializeH2();db.createTenant("finance");db.createGroup("finance","linux");
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        origin="http://127.0.0.1:"+server.getAddress().getPort();
        server.createContext("/service",exchange->{
            try{
                calls.incrementAndGet();
                observedId.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                observedToken.set(exchange.getRequestHeaders().getFirst("X-Kalachakra-Claim-Token"));
                observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                exchange.getRequestBody().readAllBytes();
                int code=response.get();
                if(code==302)exchange.getResponseHeaders().set("Location",origin+"/service");
                exchange.sendResponseHeaders(code,-1);
            }finally{exchange.close();}
        });
        server.start();
    }
    @AfterEach void close(){server.stop(0);}
    HttpDispatcher dispatcher(){return new HttpDispatcher(db,new HttpTransport("finance="+origin,(t,r)->"test-secret"));}
    String fire(String job,boolean safe,int attempts,int callback){
        var spec=new HttpDispatch(origin+"/service","POST",3,"credential",safe,callback);
        var s=db.createJob(new PlatformStore.Job("finance",job,null,null,"{}",attempts,DispatchType.HTTP,spec),
            "0 0 1 1 *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        return db.scheduler.trigger(s.id()).id();
    }
    void sql(String q)throws Exception{try(var c=ds.getConnection();var st=c.createStatement()){st.executeUpdate(q);}}
    String status(String id){return db.execution(id).orElseThrow().status();}
    String outbox(String id)throws Exception{try(var c=ds.getConnection();var st=c.prepareStatement("SELECT state FROM event_outbox WHERE id=?")){
        st.setString(1,id);try(var r=st.executeQuery()){assertTrue(r.next());return r.getString(1);}
    }}
    @Test void directSuccessWithNoMqAndSeparateRoutes()throws Exception{
        String id=fire("http",false,1,0);
        var mq=db.createJob(new PlatformStore.Job("finance","mq","linux","noop","hello",1),
            "0 0 1 1 *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        var mqId=db.scheduler.trigger(mq.id()).id();
        assertEquals(1,new OutboxPublisher(db,new MemoryBroker(),Duration.ofSeconds(60)).tick(10).published());
        assertEquals("READY",outbox(id));assertEquals("SENT",outbox(mqId));
        assertTrue(db.claimExecution(id,db.execution(id).orElseThrow().queue(),Duration.ofSeconds(30)).isEmpty());
        assertEquals(1,dispatcher().tick(10).handled());
        assertEquals("SUCCEEDED",status(id));assertEquals("SENT",outbox(id));assertEquals(id,observedId.get());
        assertEquals("Bearer test-secret",observedAuth.get());assertNull(observedToken.get());
        assertEquals("SUCCEEDED",db.attempts(id).getFirst().status());assertEquals(1,calls.get());
    }
    @Test void idempotentRetryAndTerminalFailure()throws Exception{
        String id=fire("safe",true,2,0);response.set(503);
        dispatcher().tick(10);assertEquals("PENDING",status(id));assertEquals("READY",outbox(id));
        assertEquals("RETRY",db.attempts(id).getFirst().status());sql("UPDATE event_outbox SET available_at=0");
        dispatcher().tick(10);assertEquals("FAILED",status(id));assertEquals("SENT",outbox(id));
        assertEquals(2,calls.get());assertEquals(id,observedId.get());assertEquals("FAILED",db.attempts(id).getLast().status());
    }
    @Test void acceptedCallbackAndTimeout()throws Exception{
        response.set(202);String a=fire("async",false,1,30);dispatcher().tick(10);
        assertEquals("RUNNING",status(a));assertEquals("SENT",outbox(a));String token=observedToken.get();assertNotNull(token);
        assertFalse(db.completeHttpCallback(a,token,1,PlatformStore.Completion.RETRY,"retry"));
        assertTrue(db.completeHttpCallback(a,token,1,PlatformStore.Completion.SUCCEEDED,"done"));
        assertEquals("SUCCEEDED",status(a));
        String b=fire("missing-callback",false,1,30);dispatcher().tick(10);
        sql("UPDATE executions SET lease_until=0 WHERE id='"+b+"'");
        assertEquals(1,dispatcher().tick(10).expired());assertEquals("FAILED",status(b));assertEquals("SENT",outbox(b));
        assertEquals("EXPIRED",db.attempts(b).getFirst().status());assertEquals(2,calls.get());
        assertFalse(db.completeHttpCallback(b,observedToken.get(),1,PlatformStore.Completion.SUCCEEDED,"late"));
    }
    @Test void acceptedWithoutCallbackIsNotSuccessAndRedirectNotFollowed()throws Exception{
        response.set(202);String a=fire("nocallback",false,1,0);dispatcher().tick(10);assertEquals("FAILED",status(a));
        response.set(302);String b=fire("redirect",false,1,0);dispatcher().tick(10);assertEquals("FAILED",status(b));
        assertEquals(2,calls.get());
    }
    @Test void safeCrashRecoveryAndUnsafeNoReplay()throws Exception{
        String a=fire("safe-crash",true,2,0),b=fire("unsafe-crash",false,1,0);
        assertTrue(db.claimHttp(a,Duration.ofSeconds(90)).isPresent());assertTrue(db.claimHttp(b,Duration.ofSeconds(90)).isPresent());
        sql("UPDATE executions SET lease_until=0");sql("UPDATE event_outbox SET lease_until=0");
        dispatcher().tick(10);assertEquals("SUCCEEDED",status(a));assertEquals("FAILED",status(b));
        assertEquals("EXPIRED",db.attempts(a).getFirst().status());assertEquals("CANCELLED",outbox(b));assertEquals(1,calls.get());
    }
    @Test void competingDispatchersCannotClaimSameOccurrence()throws Exception{
        String a=fire("race",false,1,0);
        try(var pool=Executors.newFixedThreadPool(2)){
            var x=pool.submit(()->dispatcher().tick(10));var y=pool.submit(()->dispatcher().tick(10));
            x.get(10,TimeUnit.SECONDS);y.get(10,TimeUnit.SECONDS);
        }
        assertEquals(1,calls.get());assertEquals("SUCCEEDED",status(a));assertEquals(1,db.attempts(a).size());
    }
    @Test void unapprovedOriginAndUnsafeRetriesRejected()throws Exception{
        String a=fire("blocked",false,1,0);
        new HttpDispatcher(db,new HttpTransport("other="+origin,(t,r)->null)).tick(10);
        assertEquals("FAILED",status(a));assertEquals("CANCELLED",outbox(a));assertEquals(0,calls.get());
        assertThrows(IllegalArgumentException.class,()->fire("unsafe",false,2,0));
        assertThrows(IllegalArgumentException.class,()->new HttpDispatch("http://user:secret@localhost/x","GET",3,null,false,0));
    }
    @Test void actualTimeoutDoesNotReplayUnsafeJob()throws Exception{
        server.createContext("/slow",exchange->{
            try{
                calls.incrementAndGet();Thread.sleep(1500);exchange.sendResponseHeaders(200,-1);
            }catch(InterruptedException ex){Thread.currentThread().interrupt();}
            finally{exchange.close();}
        });
        var spec=new HttpDispatch(origin+"/slow","POST",1,null,false,0);
        var schedule=db.createJob(new PlatformStore.Job("finance","slow",null,null,"{}",1,DispatchType.HTTP,spec),
            "0 0 1 1 *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        String id=db.scheduler.trigger(schedule.id()).id();
        dispatcher().tick(10);
        assertEquals("FAILED",status(id));assertEquals("CANCELLED",outbox(id));
        assertTrue(db.execution(id).orElseThrow().result().contains("outcome unknown"));
        dispatcher().tick(10);assertEquals(1,calls.get());
    }
    @Test void retryKeepsExecutionIdAndEventuallySucceeds()throws Exception{
        String id=fire("eventual",true,2,0);response.set(503);dispatcher().tick(10);
        assertEquals(id,observedId.get());sql("UPDATE event_outbox SET available_at=0");
        response.set(204);dispatcher().tick(10);assertEquals("SUCCEEDED",status(id));
        assertEquals(id,observedId.get());assertEquals("SENT",outbox(id));assertEquals(2,calls.get());
    }
}
