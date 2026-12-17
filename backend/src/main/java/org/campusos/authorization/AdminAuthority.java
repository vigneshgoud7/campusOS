package org.campusos.authorization;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record AdminAuthority(UUID tenant, UUID member, List<Delegation> delegations) {
    public record Delegation(UUID campusId, OffsetDateTime until) {}

    public boolean institutionWide() {
        return delegations.stream().anyMatch(d -> d.campusId() == null);
    }

    public List<UUID> campuses() {
        return delegations.stream().map(Delegation::campusId).filter(java.util.Objects::nonNull).distinct().toList();
    }

    public void requireScope(UUID campus) {
        if (!institutionWide() && !campuses().contains(campus)) throw denied();
    }

    public void requireDuration(UUID campus, OffsetDateTime until) {
        if (delegations.stream().noneMatch(d -> (d.campusId() == null || d.campusId().equals(campus))
                && (d.until() == null || until != null && !until.isAfter(d.until())))) throw denied();
    }

    public static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Outside your delegated authority");
    }
}
