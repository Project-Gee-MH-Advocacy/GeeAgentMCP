package com.projectgee.mcp;

import com.projectgee.mcp.PublicCatalogue.Metadata;
import com.projectgee.mcp.PublicSourceTool.Params;
import com.projectgee.mcp.PublicSourceTool.Reply;
import com.projectgee.mcp.PublicSourceTool.Status;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** One instance per active view. Callers render the current snapshot and discard older views. */
public final class SourceLookupClient {
    private static final long TIMEOUT_SECONDS = 5;

    public enum State { EMPTY, REVIEW, PENDING, READY, UNAVAILABLE, CANCELLED }

    /** Identity binds approval to this review, even when the same source is selected twice. */
    public static final class Review {
        private final Metadata selected;

        private Review(Metadata selected) {
            this.selected = selected;
        }

        public String sourceId() { return selected.sourceId(); }
        public String destination() { return PublicSourceTool.NAME; }
        public String purpose() { return "Check the title, edition and link for this public source."; }
    }

    @FunctionalInterface
    public interface LocalAdapter {
        /** Return a fresh future immediately. Do not block, retry or open a destination. */
        CompletableFuture<Reply> submit(Params request);
    }

    private final Supplier<PublicCatalogue> index;
    private final Clock clock;
    private final LocalAdapter adapter;
    private long selectionVersion;
    private Review current;
    private State state = State.EMPTY;
    private CompletableFuture<Reply> pending;

    public SourceLookupClient(Supplier<PublicCatalogue> index, Clock clock, LocalAdapter adapter) {
        this.index = Objects.requireNonNull(index);
        this.clock = Objects.requireNonNull(clock);
        this.adapter = Objects.requireNonNull(adapter);
    }

    /** Replace any prior review or result. Selecting a source does not invoke the tool. */
    public synchronized Optional<Review> select(String id) {
        // Cancellation and resolution can each start a newer selection before this one has a Review.
        long version = ++selectionVersion;
        clear(State.UNAVAILABLE);
        if (version != selectionVersion) return Optional.empty();
        Optional<Metadata> selected = PublicSourceTool.resolve(index, clock, id);
        if (version != selectionVersion || selected.isEmpty()) return Optional.empty();
        current = new Review(selected.get());
        state = State.REVIEW;
        return Optional.of(current);
    }

    /** Accept exactly one explicit approval. True means consumed, not that the tool returned a result. */
    public synchronized boolean approve(Review review) {
        if (state != State.REVIEW || review != current || !revalidate()) return false;
        state = State.PENDING;
        try {
            CompletableFuture<Reply> reply = Objects.requireNonNull(adapter.submit(new Params(review.sourceId())));
            if (!isPending(review)) {
                reply.cancel(false);
                return true;
            }
            pending = reply;
            reply.orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .whenComplete((value, error) -> finish(review, error == null ? value : null));
        } catch (RuntimeException unavailable) {
            finish(review, null);
        }
        return true;
    }

    /** Decline a review, cancel an in-flight lookup or dismiss a result. Stale UI events have no effect. */
    public synchronized void cancel(Review review) {
        if (review != null && current == review) clear(State.CANCELLED);
    }

    public synchronized State state() {
        revalidate();
        return state;
    }

    /** Return only the selected, independently approved values, never a remote object or a clickable action. */
    public synchronized Optional<Metadata> result() {
        return revalidate() && state == State.READY ? Optional.of(current.selected) : Optional.empty();
    }

    private boolean revalidate() {
        Review review = current;
        if (review == null) return false;
        State before = state;
        boolean valid = PublicSourceTool.resolve(index, clock, review.sourceId())
                .filter(review.selected::equals).isPresent();
        // The supplier or clock can synchronously cancel, replace or approve the review.
        if (current != review || state != before) return false;
        if (!valid) clear(State.UNAVAILABLE);
        return valid;
    }

    private boolean isPending(Review review) {
        return state == State.PENDING && current == review;
    }

    private synchronized void finish(Review review, Reply reply) {
        if (!isPending(review)) return;
        pending = null;
        if (reply == null || reply.status() != Status.AVAILABLE
                || !review.selected.fields().equals(reply.structuredContent())) {
            clear(State.UNAVAILABLE);
            return;
        }
        if (revalidate()) state = State.READY;
    }

    private void clear(State next) {
        // Invalidate before cancellation, which can synchronously execute completion handlers.
        CompletableFuture<Reply> previous = pending;
        pending = null;
        current = null;
        state = next;
        if (previous != null) previous.cancel(false);
    }
}
