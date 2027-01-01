package io.kalachakra.dispatch.app;

import com.sun.net.httpserver.HttpServer;
import io.kalachakra.dispatch.app.deadline.*;
import io.kalachakra.dispatch.domain.DeadlinePolicy.AlertType;
import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.DeadlineStore;
import io.kalachakra.dispatch.runtime.deadline.AlertNotifier;
import org.junit.jupiter.api.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import tools.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class DeadlineNotifierTest {
    private DeadlineStore.Claim claim(AlertType type,String destination){
        return new DeadlineStore.Claim(new DeadlineStore.Alert("exec-1","finance","report",1000,2000,"RUNNING",type,"SENDING",1,null,null),destination,null,"never-send-this-token");
    }
    @Test void emailIncludesOnlyStandardDeadlineDetails()throws Exception{
        var sent=new AtomicReference<SimpleMailMessage>();
        var mail=new JavaMailSenderImpl(){@Override public void send(SimpleMailMessage message){sent.set(message);}};
        new EmailNotifier(mail,"scheduler@example.com").send(claim(AlertType.EMAIL,"ops@example.com"));
        assertEquals("ops@example.com",sent.get().getTo()[0]);
        assertTrue(sent.get().getSubject().contains("finance/report"));
        assertTrue(sent.get().getText().contains("exec-1"));
        assertTrue(sent.get().getText().contains("RUNNING"));
        assertFalse(sent.get().getText().contains("never-send-this-token"));
    }
    @Test void webhookUsesAllowlistAndStableIdempotencyKey()throws Exception{
        var received=new AtomicReference<String>();
        var key=new AtomicReference<String>();
        var claimHeader=new AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/alerts",exchange->{
            received.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            key.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            claimHeader.set(exchange.getRequestHeaders().getFirst("X-Kalachakra-Claim-Token"));
            exchange.sendResponseHeaders(204,-1);exchange.close();
        });
        server.start();
        try{
            String origin="http://127.0.0.1:"+server.getAddress().getPort();
            var mapper=new ObjectMapper();
            var notifier=new WebhookNotifier(new HttpTransport("finance="+origin,(t,r)->null),mapper);
            notifier.send(claim(AlertType.WEBHOOK,origin+"/alerts"));
            assertEquals("deadline-exec-1",key.get());assertNull(claimHeader.get());
            assertEquals("DEADLINE_BREACHED",mapper.readTree(received.get()).path("eventType").asText());
            assertEquals("exec-1",mapper.readTree(received.get()).path("executionId").asText());
            var denied=new WebhookNotifier(new HttpTransport("",(t,r)->null),mapper);
            assertFalse(assertThrows(AlertNotifier.DeliveryFailure.class,()->denied.send(claim(AlertType.WEBHOOK,origin+"/alerts"))).retryable());
        }finally{server.stop(0);}
    }
}
