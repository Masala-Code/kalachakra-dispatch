package io.kalachakra.dispatch.domain;

import java.util.List;
import java.util.HashSet;

/** Success-only, all-of prerequisite policy for a single job. */
public record DependencyPolicy(List<String> prerequisiteJobIds, int maxWaitSeconds) {
    public DependencyPolicy {
        if (prerequisiteJobIds == null || prerequisiteJobIds.size() > 100)
            throw new IllegalArgumentException("Specify 0..100 prerequisite jobs");
        prerequisiteJobIds.forEach(Identifiers::identifier);
        if (new HashSet<>(prerequisiteJobIds).size() != prerequisiteJobIds.size())
            throw new IllegalArgumentException("Duplicate prerequisite");
        if (prerequisiteJobIds.isEmpty() ? maxWaitSeconds != 0 : maxWaitSeconds < 1 || maxWaitSeconds > 604800)
            throw new IllegalArgumentException("Wait 1..604800 seconds (0 to clear)");
        prerequisiteJobIds = List.copyOf(prerequisiteJobIds);
    }
}
