package io.kalachakra.dispatch.app.lifecycle;

import io.kalachakra.dispatch.app.deadline.*;
import io.kalachakra.dispatch.domain.DeadlinePolicy.AlertType;
import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.deadline.*;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import java.util.EnumMap;

@Component
@ConditionalOnProperty(name="kalachakra.alert-publisher-enabled",havingValue="true")
public final class AlertPublisherLifecycle {
    private RuntimeTask task;
    @Bean ApplicationRunner alertPublisherRunner(PlatformStore db,MeterRegistry meters,Environment env,ObjectMapper mapper,
        ObjectProvider<JavaMailSender> mail,@Value("${kalachakra.alert-mail-from}") String from,
        @Value("${kalachakra.http-allowed-origins}") String origins,@Value("${kalachakra.alert-poll-ms}") long poll){
        return args->{
            var notifiers=new EnumMap<AlertType,AlertNotifier>(AlertType.class);
            var transport=new HttpTransport(origins,(tenant,ref)->env.getProperty("kalachakra.http-auth."+tenant+"."+ref));
            notifiers.put(AlertType.WEBHOOK,new WebhookNotifier(transport,mapper));
            var sender=mail.getIfAvailable();
            if(sender!=null&&!from.isBlank())notifiers.put(AlertType.EMAIL,new EmailNotifier(sender,from));
            var publisher=new AlertPublisher(db.deadlines,notifiers);
            task=new RuntimeTask("deadline-alert-publisher",meters,()->meters.counter("kalachakra.deadline.notifications.sent").increment(publisher.tick(1)),poll);
        };
    }
    @PreDestroy void stop(){if(task!=null)task.close();}
}
