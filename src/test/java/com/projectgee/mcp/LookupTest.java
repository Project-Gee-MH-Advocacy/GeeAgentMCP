package com.projectgee.mcp;

import com.projectgee.mcp.PublicCatalogue.Metadata;
import com.projectgee.mcp.PublicSourceTool.Params;
import com.projectgee.mcp.PublicSourceTool.Reply;
import com.projectgee.mcp.PublicSourceTool.Status;
import com.projectgee.mcp.SourceLookupClient.Review;
import com.projectgee.mcp.SourceLookupClient.State;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class LookupTest {
    private static final Instant NOW = Instant.parse("2030-05-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Metadata DEMO = new Metadata("DEMO-007", "Sample Library room schedule",
            "2", "https://example.org/guides/sample");
    private static final Metadata MAP = new Metadata("MAP-008", "Library map", "1", "https://example.org/map");
    private static final PublicCatalogue INDEX = new PublicCatalogue(List.of(DEMO, MAP), NOW.plusSeconds(60));
    private static final PublicCatalogue EXPIRED = new PublicCatalogue(List.of(DEMO), NOW);
    private static final Map<String, Object> REQUEST = Map.of("name", "lookup_public_source",
            "arguments", Map.of("sourceId", "DEMO-007"));
    private static final Reply EXPECTED = new Reply(Status.AVAILABLE, Map.of(
            "sourceId", "DEMO-007", "title", "Sample Library room schedule",
            "edition", "2", "url", "https://example.org/guides/sample"));

    private LookupTest() {}

    public static void main(String[] args) {
        toolBoundary();
        trustedIndex();
        approval();
        matchAllFields();
        cancellation();
        reentrantCancellation();
        reentrantRevalidation();
        nestedApproval();
        reentrantSelection();
        revalidation();
        unavailable();
        System.out.println("GeeAgentMCP checks passed.");
    }

    private static void toolBoundary() {
        AtomicInteger reads = new AtomicInteger();
        PublicSourceTool tool = new PublicSourceTool(() -> {
            reads.incrementAndGet();
            return INDEX;
        }, CLOCK);
        Reply bad = new Reply(Status.INVALID_ARGUMENTS, Map.of());
        assert tool.call(null).equals(bad);
        assert tool.call(Map.of()).equals(bad);
        assert tool.call(Map.of("name", PublicSourceTool.NAME, "arguments", DEMO.sourceId())).equals(bad);
        rejects(() -> new Params(null));
        rejects(() -> new Reply(Status.UNAVAILABLE, DEMO.fields()));
        assert !new Params(DEMO.sourceId()).toString().contains(DEMO.sourceId());
        assert tool.call(Map.of("name", "different", "arguments", REQUEST.get("arguments"))).equals(bad);
        assert tool.call(Map.of("name", PublicSourceTool.NAME, "arguments", REQUEST.get("arguments"),
                "question", "fictional")).equals(bad);
        assert tool.call(Map.of("name", PublicSourceTool.NAME,
                "arguments", Map.of("sourceId", DEMO.sourceId(), "question", "fictional"))).equals(bad);
        for (Object value : List.of(7, true, List.of(DEMO.sourceId()), "demo-007", "A-000", "ABCDEFGHIJKLM-007",
                "DEMO-7", "DEMO-007\n", " DEMO-007", "DEMO-007,MAP-008", "DEMO-００７", DEMO.url())) {
            assert tool.call(Map.of("name", PublicSourceTool.NAME, "arguments", Map.of("sourceId", value))).equals(bad);
        }
        assert reads.get() == 0;
        assert tool.call(REQUEST).equals(EXPECTED);
        assert reads.get() == 1;
        assert Params.parse(REQUEST).orElseThrow().fields().equals(REQUEST);
        Reply unknown = tool.call(new Params("AA-000").fields());
        assert unknown.equals(new Reply(Status.UNAVAILABLE, Map.of()));
        assert tool.call(new Params("ABCDEFGHIJKL-999").fields()).equals(unknown);
        assert new PublicSourceTool(() -> EXPIRED, CLOCK).call(REQUEST).equals(unknown);
        assert new PublicSourceTool(() -> null, CLOCK).call(REQUEST).equals(unknown);
        assert new PublicSourceTool(() -> { throw new IllegalStateException(); }, CLOCK).call(REQUEST).equals(unknown);
        assert !EXPECTED.toString().contains(DEMO.sourceId());
    }

    private static void rejects(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid input accepted");
        } catch (IllegalArgumentException expected) {
            assert !expected.getMessage().contains(DEMO.sourceId());
        }
    }

    private static void trustedIndex() {
        assert !DEMO.toString().contains(DEMO.url());
        assert INDEX.find("bad", NOW).isEmpty();
        rejects(() -> new Metadata("bad", "Title", "2", DEMO.url()));
        for (String title : new String[] {null, " ", "x".repeat(257), "x\ny"}) {
            rejects(() -> new Metadata(DEMO.sourceId(), title, "2", DEMO.url()));
        }
        rejects(() -> new Metadata(DEMO.sourceId(), "Title", "x".repeat(65), DEMO.url()));
        rejects(() -> new Metadata(DEMO.sourceId(), "Title", "2", " "));
        rejects(() -> new Metadata(DEMO.sourceId(), "Title", "2", "https:/no-host"));
        for (String url : List.of("http://example.org", "https://name@example.org", "/guide", "https://", "file:/x")) {
            try {
                new Metadata("DEMO-007", "Title", "2", url);
                throw new AssertionError("Invalid destination accepted");
            } catch (IllegalArgumentException expected) {
                assert !expected.getMessage().contains(url);
            }
        }
        try {
            new PublicCatalogue(List.of(DEMO, DEMO), NOW);
            throw new AssertionError("Duplicate catalogue key accepted");
        } catch (IllegalArgumentException expected) {
            assert !expected.getMessage().contains(DEMO.sourceId());
        }
    }

    private static void approval() {
        AtomicInteger calls = new AtomicInteger();
        PublicSourceTool tool = new PublicSourceTool(() -> INDEX, CLOCK);
        SourceLookupClient client = new SourceLookupClient(() -> INDEX, CLOCK, params -> {
            calls.incrementAndGet();
            assert params.fields().equals(REQUEST);
            return CompletableFuture.completedFuture(tool.call(params.fields()));
        });
        assert client.select(null).isEmpty();
        assert client.select("UNKNOWN-009").isEmpty();
        client.cancel(null);
        assert client.state() == State.UNAVAILABLE;
        Review declined = client.select(DEMO.sourceId()).orElseThrow();
        client.cancel(declined);
        assert client.state() == State.CANCELLED && !client.approve(declined);
        Review review = client.select(DEMO.sourceId()).orElseThrow();
        assert review.destination().equals(PublicSourceTool.NAME) && review.sourceId().equals(DEMO.sourceId());
        assert !review.purpose().isBlank() && client.state() == State.REVIEW;
        assert !client.approve(declined) && calls.get() == 0;
        assert client.approve(review) && !client.approve(review) && calls.get() == 1;
        assert client.state() == State.READY && client.result().orElseThrow().equals(DEMO);
        client.cancel(declined);
        assert client.result().isPresent();
    }

    private static void matchAllFields() {
        for (String name : List.of("sourceId", "title", "edition", "url", "extra", "missing", "wrongType")) {
            Map<String, Object> fields = new HashMap<>(DEMO.fields());
            switch (name) {
                case "url" -> fields.put(name, "https://example.org/guides/different");
                case "missing" -> fields.remove("title");
                case "wrongType" -> fields.put("edition", 2);
                default -> fields.put(name, "changed");
            }
            SourceLookupClient client = new SourceLookupClient(() -> INDEX, CLOCK,
                    request -> CompletableFuture.completedFuture(new Reply(Status.AVAILABLE, fields)));
            assert client.approve(client.select(DEMO.sourceId()).orElseThrow());
            assert client.result().isEmpty() && client.state() == State.UNAVAILABLE;
        }
    }

    private static void cancellation() {
        for (boolean explicit : List.of(true, false)) {
            AtomicInteger attempts = new AtomicInteger();
            CompletableFuture<Reply> delayed = new CompletableFuture<>() {
                @Override public boolean cancel(boolean interrupt) {
                    attempts.incrementAndGet();
                    return false;
                }
            };
            SourceLookupClient client = new SourceLookupClient(() -> INDEX, CLOCK, request ->
                    request.sourceId().equals(DEMO.sourceId()) ? delayed :
                            CompletableFuture.completedFuture(new Reply(Status.AVAILABLE, MAP.fields())));
            Review old = client.select(DEMO.sourceId()).orElseThrow();
            assert client.approve(old) && client.state() == State.PENDING && !client.approve(old);
            if (explicit) client.cancel(old);
            assert client.approve(client.select(MAP.sourceId()).orElseThrow());
            assert attempts.get() == 1 && delayed.complete(EXPECTED);
            assert client.result().orElseThrow().equals(MAP);
        }
    }

    // The adapter can synchronously dismiss this lookup and start another before returning.
    private static void reentrantCancellation() {
        for (boolean replace : List.of(true, false)) {
            var first = new CompletableFuture<Reply>();
            var next = new CompletableFuture<Reply>();
            var selected = new AtomicReference<Review>();
            var owner = new AtomicReference<SourceLookupClient>();
            var client = new SourceLookupClient(() -> INDEX, CLOCK, request -> {
                if (request.sourceId().equals(MAP.sourceId())) return next;
                var view = owner.get();
                view.cancel(selected.get());
                if (replace) assert view.approve(view.select(MAP.sourceId()).orElseThrow());
                return first;
            });
            owner.set(client);
            selected.set(client.select(DEMO.sourceId()).orElseThrow());
            assert client.approve(selected.get()) && first.isCancelled();
            assert client.state() == (replace ? State.PENDING : State.CANCELLED);
            if (replace) {
                next.complete(new Reply(Status.UNAVAILABLE, Map.of()));
                assert client.state() == State.UNAVAILABLE && client.result().isEmpty();
            }
        }
    }

    // Only the next read runs the callback. A lookup started by that callback sees the normal index.
    private static final class CallbackCatalogue implements Supplier<PublicCatalogue> {
        private Supplier<PublicCatalogue> next = () -> INDEX;

        @Override public PublicCatalogue get() {
            var read = next;
            next = () -> INDEX;
            return read.get();
        }
    }

    private static void reentrantRevalidation() {
        for (String operation : List.of("approve", "complete", "state", "result")) {
            for (PublicCatalogue snapshot : List.of(INDEX, EXPIRED)) {
                reentrantRevalidation(operation, snapshot, false);
                reentrantRevalidation(operation, snapshot, true);
            }
        }
    }

    private static void reentrantRevalidation(String operation, PublicCatalogue snapshot, boolean replace) {
        var catalogue = new CallbackCatalogue();
        var calls = new AtomicInteger();
        var first = new CompletableFuture<Reply>();
        var client = new SourceLookupClient(catalogue, CLOCK, request ->
                calls.incrementAndGet() == 1 ? first : CompletableFuture.completedFuture(EXPECTED));
        Review original = client.select(DEMO.sourceId()).orElseThrow();
        boolean approving = operation.equals("approve");
        if (!approving) assert client.approve(original);
        if (operation.equals("state") || operation.equals("result")) assert first.complete(EXPECTED);

        var replacement = new AtomicReference<Review>();
        catalogue.next = () -> {
            if (replace) replacement.set(client.select(DEMO.sourceId()).orElseThrow());
            else client.cancel(original);
            return snapshot;
        };
        State expected = replace ? State.REVIEW : State.CANCELLED;
        switch (operation) {
            case "approve" -> {
                boolean consumed = client.approve(original);
                assert !consumed : "consumed=" + consumed + " calls=" + calls + " state=" + client.state();
            }
            case "complete" -> { assert first.complete(EXPECTED); }
            case "state" -> { assert client.state() == expected; }
            case "result" -> { assert client.result().isEmpty(); }
            default -> throw new AssertionError(operation);
        }
        assert calls.get() == (approving ? 0 : 1);
        assert client.state() == expected && client.result().isEmpty() && !client.approve(original);
        if (replace) {
            assert client.approve(replacement.get());
            if (approving) assert first.complete(EXPECTED);
            assert client.result().orElseThrow().equals(DEMO);
        }
    }

    private static void nestedApproval() {
        var catalogue = new CallbackCatalogue();
        var calls = new AtomicInteger();
        var tool = new PublicSourceTool(() -> INDEX, CLOCK);
        var client = new SourceLookupClient(catalogue, CLOCK, request -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(tool.call(request.fields()));
        });
        Review original = client.select(DEMO.sourceId()).orElseThrow();
        catalogue.next = () -> {
            assert client.approve(original);
            return INDEX;
        };
        assert !client.approve(original) && calls.get() == 1 && client.state() == State.READY;
        catalogue.next = () -> {
            assert client.approve(client.select(MAP.sourceId()).orElseThrow());
            return INDEX;
        };
        assert client.result().isEmpty();
        assert client.result().orElseThrow().equals(MAP);
    }

    private static void reentrantSelection() {
        var catalogue = new CallbackCatalogue();
        var first = new CompletableFuture<Reply>();
        var client = new SourceLookupClient(catalogue, CLOCK, request -> first);
        assert client.approve(client.select(DEMO.sourceId()).orElseThrow());
        var replacement = new AtomicReference<Review>();
        first.whenComplete((value, error) -> replacement.set(client.select(MAP.sourceId()).orElseThrow()));
        assert client.select(DEMO.sourceId()).isEmpty() && first.isCancelled();
        client.cancel(replacement.get());
        assert client.state() == State.CANCELLED;
        catalogue.next = () -> {
            client.cancel(client.select(MAP.sourceId()).orElseThrow());
            return INDEX;
        };
        assert client.select(DEMO.sourceId()).isEmpty() && client.state() == State.CANCELLED;
    }

    private static void revalidation() {
        AtomicReference<PublicCatalogue> current = new AtomicReference<>(INDEX);
        CompletableFuture<Reply> delayed = new CompletableFuture<>();
        var calls = new AtomicInteger();
        SourceLookupClient client = new SourceLookupClient(current::get, CLOCK, request ->
                calls.incrementAndGet() == 1 ? delayed : CompletableFuture.completedFuture(EXPECTED));
        Review stale = client.select(DEMO.sourceId()).orElseThrow();
        current.set(EXPIRED);
        assert !client.approve(stale) && client.state() == State.UNAVAILABLE && calls.get() == 0;
        current.set(INDEX);
        assert client.approve(client.select(DEMO.sourceId()).orElseThrow());
        current.set(new PublicCatalogue(List.of(new Metadata(DEMO.sourceId(), DEMO.title(), "3", DEMO.url())),
                NOW.plusSeconds(60)));
        delayed.complete(EXPECTED);
        assert client.result().isEmpty();
        current.set(INDEX);
        assert client.result().isEmpty();
        Review review = client.select(DEMO.sourceId()).orElseThrow();
        var copy = new Metadata(DEMO.sourceId(), DEMO.title(), DEMO.edition(), DEMO.url());
        current.set(new PublicCatalogue(List.of(copy), NOW.plusSeconds(60)));
        assert client.approve(review) && client.result().orElseThrow() == DEMO;
        current.set(EXPIRED);
        assert client.result().isEmpty();
    }

    private static void unavailable() {
        AtomicInteger calls = new AtomicInteger();
        SourceLookupClient client = new SourceLookupClient(() -> INDEX, CLOCK, request -> {
            if (calls.incrementAndGet() == 1) return CompletableFuture.failedFuture(new IllegalStateException());
            throw new IllegalStateException();
        });
        Review first = client.select(DEMO.sourceId()).orElseThrow();
        assert client.approve(first) && client.state() == State.UNAVAILABLE;
        assert !client.approve(first) && calls.get() == 1;
        assert client.approve(client.select(DEMO.sourceId()).orElseThrow());
        assert calls.get() == 2 && client.state() == State.UNAVAILABLE && client.result().isEmpty();
    }
}
