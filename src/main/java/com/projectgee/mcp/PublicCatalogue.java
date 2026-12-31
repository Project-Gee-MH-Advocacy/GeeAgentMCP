package com.projectgee.mcp;

import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** A snapshot populated exclusively from the reviewed public index. */
public final class PublicCatalogue {
    private static final Pattern ID = Pattern.compile("[A-Z]{2,12}-[0-9]{3}");
    private final Map<String, Metadata> approved;
    private final Instant expiresAt;

    /** A display label and an exact, previously approved destination. No URL is visited. */
    public record Metadata(String sourceId, String title, String edition, String url) {
        public Metadata {
            if (!validId(sourceId) || !label(title, 256) || !label(edition, 64) || !approvedUrl(url)) {
                throw new IllegalArgumentException("Invalid public metadata");
            }
        }

        /** The four fields of the structuredContent object, with no protocol envelope. */
        public Map<String, String> fields() {
            return Map.of("sourceId", sourceId, "title", title, "edition", edition, "url", url);
        }

        @Override public String toString() { return "Metadata[redacted]"; }
    }

    /** Reject duplicate identifiers rather than allowing row order to select an edition. */
    public PublicCatalogue(List<Metadata> entries, Instant expiresAt) {
        this.expiresAt = Objects.requireNonNull(expiresAt);
        Map<String, Metadata> rows = new HashMap<>();
        for (Metadata item : entries) {
            if (rows.putIfAbsent(item.sourceId(), item) != null) {
                throw new IllegalArgumentException("Ambiguous public catalogue");
            }
        }
        approved = Map.copyOf(rows);
    }

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    Optional<Metadata> find(String id, Instant now) {
        if (!validId(id) || !now.isBefore(expiresAt)) return Optional.empty();
        return Optional.ofNullable(approved.get(id));
    }

    private static boolean label(String value, int limit) {
        return value != null && value.length() <= limit && !value.isBlank()
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean approvedUrl(String value) {
        if (!label(value, 2048)) return false;
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }
}
