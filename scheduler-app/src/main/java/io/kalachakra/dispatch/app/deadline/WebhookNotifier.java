package io.kalachakra.dispatch.app.deadline;

import io.kalachakra.dispatch.domain.HttpDispatch;
import io.kalachakra.dispatch.http.HttpTransport;
import io.kalachakra.dispatch.persistence.DeadlineStore;
import io.kalachakra.dispatch.runtime.deadline.AlertNotifier;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;

public final class WebhookNotifier implements AlertNotifier {
    private final HttpTransport transport;
    private final ObjectMapper mapper;
    public WebhookNotifier(HttpTransport transport,ObjectMapper mapper){this.transport=transport;this.mapper=mapper;}
    @Override public void send(DeadlineStore.Claim claim)throws Exception{
        var a=claim.alert();
        var body=mapper.writeValueAsString(Map.of("eventType","DEADLINE_BREACHED","alertId",a.id(),"executionId",a.id(),
            "tenantId",a.tenantId(),"jobId",a.jobId(),"deadlineAt",Instant.ofEpochMilli(a.deadlineAt()).toString(),
            "breachedAt",Instant.ofEpochMilli(a.detectedAt()).toString(),"executionStatus",a.executionStatus()));
        int status;
        try{
            status=transport.notify(a.tenantId(),new HttpDispatch(claim.destination(),"POST",15,claim.authenticationRef(),true,0),body,a.id(),a.attempts());
        }catch(IllegalArgumentException e){throw new DeliveryFailure("WEBHOOK_CONFIGURATION",false);}
        if(status<200||status>=300)throw new DeliveryFailure("HTTP_"+status,status==408||status==429||status>=500);
    }
}
