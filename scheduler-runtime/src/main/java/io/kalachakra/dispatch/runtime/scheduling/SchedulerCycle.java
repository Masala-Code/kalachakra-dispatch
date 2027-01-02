package io.kalachakra.dispatch.runtime.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import java.util.Objects;

/** One scheduler pass, independent of Spring and its polling thread. */
public final class SchedulerCycle {
    private static final Logger LOG=LoggerFactory.getLogger(SchedulerCycle.class);
    private final PlatformStore store;
    public SchedulerCycle(PlatformStore store){this.store=Objects.requireNonNull(store);}
    public int tick(int batch){
        if(batch<1||batch>1000)throw new IllegalArgumentException("Batch 1..1000");
        long start=System.nanoTime();
        int reconciled=store.recoverFixedDelay();
        int fires=store.scheduler.tick(batch);
        int resolved=store.dependencies.reconcile(batch);
        if(fires>0||reconciled>0||resolved>0)LOG.info("scheduler_cycle_completed fires={} fixedDelayReconciled={} dependencyResolved={} elapsedMs={}",fires,reconciled,resolved,(System.nanoTime()-start)/1_000_000);
        return fires;
    }
}
