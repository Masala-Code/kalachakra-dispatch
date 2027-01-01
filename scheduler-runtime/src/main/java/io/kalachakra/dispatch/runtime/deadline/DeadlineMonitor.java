package io.kalachakra.dispatch.runtime.deadline;

import io.kalachakra.dispatch.persistence.DeadlineStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DeadlineMonitor {
    private static final Logger LOG=LoggerFactory.getLogger(DeadlineMonitor.class);
    private final DeadlineStore store;
    public DeadlineMonitor(DeadlineStore store){this.store=store;}
    public int tick(int batch){
        int count=store.monitor(batch);
        if(count>0)LOG.warn("deadline_breaches_recorded count={}",count);
        return count;
    }
}
