package io.kalachakra.dispatch.runtime.deadline;

import io.kalachakra.dispatch.domain.DeadlinePolicy.AlertType;
import io.kalachakra.dispatch.persistence.DeadlineStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.Map;

public final class AlertPublisher {
    private static final Logger LOG=LoggerFactory.getLogger(AlertPublisher.class);
    private final DeadlineStore store;
    private final Map<AlertType,AlertNotifier> notifiers;
    public AlertPublisher(DeadlineStore store,Map<AlertType,AlertNotifier> notifiers){this.store=store;this.notifiers=Map.copyOf(notifiers);}
    public int tick(int batch){
        int count=0;
        for(String id:store.dueAlerts(batch)){
            var claim=store.claim(id);
            if(claim.isEmpty())continue;
            var c=claim.get();var notifier=notifiers.get(c.alert().alertType());
            try {
                if(notifier==null)throw new AlertNotifier.DeliveryFailure("NOTIFIER_UNCONFIGURED",false);
                notifier.send(c);
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();break; // lease allows restart recovery
            }catch(AlertNotifier.DeliveryFailure e){
                store.failed(c,e.retryable(),e.getMessage());
                LOG.warn("deadline_notification_failed alertId={} type={} retryable={}",id,c.alert().alertType(),e.retryable());
                continue;
            }catch(Exception e){
                store.failed(c,true,"NOTIFICATION_ERROR");
                LOG.warn("deadline_notification_failed alertId={} type={} errorType={}",id,c.alert().alertType(),e.getClass().getSimpleName());
                continue;
            }
            if(store.delivered(c)){count++;LOG.info("deadline_notification_sent alertId={} type={}",id,c.alert().alertType());}
        }
        return count;
    }
}
