package io.kalachakra.dispatch.domain;

/** Optional completion deadline. The policy is snapshotted when a fire is persisted. */
public record DeadlinePolicy(Reference reference, int intervalSeconds, AlertType alertType,
                             String alertDestination, String authenticationRef) {
    public enum Reference { SCHEDULED_TIME, TRIGGER_TIME, EXECUTION_START_TIME }
    public enum AlertType { EMAIL, WEBHOOK }

    public DeadlinePolicy {
        if (reference == null || alertType == null || intervalSeconds < 1 || intervalSeconds > 31_536_000)
            throw new IllegalArgumentException("Deadline reference and alert type required; interval 1..31536000 seconds");
        if (alertDestination == null || alertDestination.length() > 2000)
            throw new IllegalArgumentException("Invalid alert destination");
        if (alertType == AlertType.EMAIL) {
            // Deliberately one plain mailbox; no display names, address lists or header injection.
            if (alertDestination.length() > 254 || !alertDestination.matches("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+") ||
                authenticationRef != null)
                throw new IllegalArgumentException("EMAIL requires one mailbox and no authentication reference");
        } else {
            var uri = HttpDispatch.validateUri(alertDestination);
            if (uri.getRawQuery() != null) throw new IllegalArgumentException("Webhook URL must not contain query credentials");
            if (authenticationRef != null) Identifiers.identifier(authenticationRef);
        }
    }
}
