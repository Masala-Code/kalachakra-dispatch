package io.kalachakra.dispatch.app.deadline;

import io.kalachakra.dispatch.persistence.DeadlineStore;
import io.kalachakra.dispatch.runtime.deadline.AlertNotifier;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import java.time.Instant;

/** A fixed plain-text template; no job payloads, tokens or customer-provided headers. */
public final class EmailNotifier implements AlertNotifier {
    private final JavaMailSender sender;
    private final String from;
    public EmailNotifier(JavaMailSender sender,String from){this.sender=sender;this.from=from;}
    @Override public void send(DeadlineStore.Claim claim)throws Exception {
        var a=claim.alert();
        var message=new SimpleMailMessage();
        message.setFrom(from);message.setTo(claim.destination());
        message.setSubject("[Kalachakra] Deadline Breached — "+a.tenantId()+"/"+a.jobId());
        message.setText("""
            The following job has breached its completion deadline.

            Tenant: %s
            Job: %s
            Execution ID: %s
            Completion deadline (UTC): %s
            Breach detected (UTC): %s
            Execution status at detection: %s

            Please review the execution status.
            Automated notification from Kalachakra Dispatch.
            """.formatted(a.tenantId(),a.jobId(),a.id(),Instant.ofEpochMilli(a.deadlineAt()),Instant.ofEpochMilli(a.detectedAt()),a.executionStatus()));
        sender.send(message);
    }
}
