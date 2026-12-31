package com.projectgee.mcp;

import com.projectgee.mcp.PublicCatalogue.Metadata;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** Read-only adapter for the params object of tools/call. No JSON-RPC or network layer. */
public final class PublicSourceTool {
    public static final String NAME = "lookup_public_source";
    private final Supplier<PublicCatalogue> catalogue;
    private final Clock clock;

    public enum Status { AVAILABLE, INVALID_ARGUMENTS, UNAVAILABLE }

    /** The only representable request is a single, syntactically valid public identifier. */
    public record Params(String sourceId) {
        public Params {
            if (!PublicCatalogue.validId(sourceId)) throw new IllegalArgumentException("Invalid source selection");
        }

        public Map<String, Object> fields() {
            return Map.of("name", NAME, "arguments", Map.of("sourceId", sourceId));
        }

        public static Optional<Params> parse(Map<?, ?> params) {
            if (params == null || !params.keySet().equals(Set.of("name", "arguments"))
                    || !NAME.equals(params.get("name")) || !(params.get("arguments") instanceof Map<?, ?> args)
                    || !args.keySet().equals(Set.of("sourceId")) || !(args.get("sourceId") instanceof String id)
                    || !PublicCatalogue.validId(id)) {
                return Optional.empty();
            }
            return Optional.of(new Params(id));
        }

        @Override public String toString() { return "Params[redacted]"; }
    }

    /** An adapter may supply untrusted fields. Clients must compare them with their own snapshot. */
    public record Reply(Status status, Map<?, ?> structuredContent) {
        public Reply {
            status = Objects.requireNonNull(status);
            structuredContent = Map.copyOf(structuredContent);
            if (status != Status.AVAILABLE && !structuredContent.isEmpty()) {
                throw new IllegalArgumentException("Error results cannot carry metadata");
            }
        }

        @Override public String toString() { return "Reply[" + status + "]"; }
    }

    /** The supplier returns an immutable local snapshot or null when unavailable. */
    public PublicSourceTool(Supplier<PublicCatalogue> catalogue, Clock clock) {
        this.catalogue = Objects.requireNonNull(catalogue);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Validate the entire request before accessing the allowlist. Never echo rejected arguments. */
    public Reply call(Map<?, ?> params) {
        Optional<Params> request = Params.parse(params);
        if (request.isEmpty()) return new Reply(Status.INVALID_ARGUMENTS, Map.of());
        Optional<Metadata> entry = resolve(catalogue, clock, request.get().sourceId());
        if (entry.isEmpty()) return new Reply(Status.UNAVAILABLE, Map.of());
        return new Reply(Status.AVAILABLE, entry.get().fields());
    }

    static Optional<Metadata> resolve(Supplier<PublicCatalogue> catalogue, Clock clock, String id) {
        if (!PublicCatalogue.validId(id)) return Optional.empty();
        try {
            PublicCatalogue snapshot = catalogue.get();
            return snapshot == null ? Optional.empty() : snapshot.find(id, clock.instant());
        } catch (RuntimeException unavailable) {
            // Supplier failures can contain sensitive catalogue details. Keep the error shape constant.
            return Optional.empty();
        }
    }
}
