package io.kalachakra.dispatch.transport;

/** At-least-once transport. Acknowledge only after a durable outcome or confirmed transfer. */
public interface Broker extends AutoCloseable {
    void publish(String queue,String executionId)throws Exception;
    interface Delivery extends AutoCloseable {
        String executionId();
        void ack()throws Exception;
        /** Confirm publication to the delayed retry queue before acknowledging. */
        void defer()throws Exception;
        /** Confirm publication to the dead-letter queue before acknowledging. */
        void deadLetter()throws Exception;
        /** Unsettled deliveries must be returned to the transport on close. */
        @Override void close()throws Exception;
    }
    @Override void close()throws Exception;
}
