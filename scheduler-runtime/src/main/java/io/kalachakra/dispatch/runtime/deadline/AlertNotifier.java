package io.kalachakra.dispatch.runtime.deadline;

import io.kalachakra.dispatch.persistence.DeadlineStore;

@FunctionalInterface
public interface AlertNotifier {
    /** Return accepted (2xx / SMTP accepted); throw DeliveryFailure for classified failures. */
    void send(DeadlineStore.Claim claim)throws Exception;
    final class DeliveryFailure extends Exception {
        private final boolean retryable;
        public DeliveryFailure(String code,boolean retryable){super(code);this.retryable=retryable;}
        public boolean retryable(){return retryable;}
    }
}
