package io.kalachakra.dispatch.cron;

import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.model.time.ExecutionTime;
import com.cronutils.parser.CronParser;
import java.time.*;
import java.util.Objects;

/** Five-field crontab; no seconds, year, macros or Quartz extensions. */
public final class CronEngine {
    public String validate(String expression) {
        var normalized = Objects.requireNonNull(expression).strip().replaceAll("\\s+", " ");
        if (normalized.split(" ").length != 5 || !normalized.matches("[0-9A-Za-z* ,/\\-]+"))
            throw new IllegalArgumentException("Expected five UNIX cron fields");
        // Reject non-UNIX letter tokens, even if a parser happens to accept them.
        for (var token : normalized.split("[^A-Za-z]+")) {
            if (!token.isEmpty() && !token.toUpperCase(java.util.Locale.ROOT).matches(
                "JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC|SUN|MON|TUE|WED|THU|FRI|SAT"))
                throw new IllegalArgumentException("Unsupported cron token: " + token);
        }
        parse(normalized);
        return normalized;
    }
    private ExecutionTime parse(String expression) {
        var cron = new CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX)).parse(expression);
        cron.validate();
        return ExecutionTime.forCron(cron);
    }
    public Instant next(String expression, ZoneId zone, Instant after) {
        var engine = parse(validate(expression));
        // Evaluate calendar fields on a synthetic UTC wall clock, then resolve via zone rules.
        // Gap: skip nonexistent local times. Overlap: use the first offset only.
        var wall = after.atZone(zone).toLocalDateTime().atZone(ZoneOffset.UTC);
        for (int i = 0; i < 10000; i++) {
            var candidate = engine.nextExecution(wall)
                .orElseThrow(() -> new IllegalArgumentException("No next execution: " + expression));
            if (!candidate.isAfter(wall)) throw new IllegalStateException("Cron did not advance");
            wall = candidate;
            var local = wall.toLocalDateTime();
            var offsets = zone.getRules().getValidOffsets(local);
            if (!offsets.isEmpty()) {
                var instant = local.toInstant(offsets.getFirst());
                if (instant.isAfter(after)) return instant;
            }
        }
        throw new IllegalStateException("Too many invalid local-time candidates");
    }
}
