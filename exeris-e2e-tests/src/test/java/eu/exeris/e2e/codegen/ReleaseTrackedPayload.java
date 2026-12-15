package eu.exeris.e2e.codegen;

import eu.exeris.kernel.spi.events.EventDescriptor;
import eu.exeris.kernel.spi.events.EventEngine;
import eu.exeris.kernel.spi.events.EventPayload;

import java.lang.foreign.MemorySegment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An {@link EventPayload} that counts the calls to {@link #close()} it receives.
 *
 * <p>A bus that dispatches on the publisher's thread wraps the payload and closes the wrapper itself,
 * so {@code isAlive()} on the original proves nothing about the handler. The asynchronous
 * {@code publish} hands the payload to the handler as it is, so a close that arrives here came from
 * the handler or from the bus, which closes a payload nobody receives.
 */
public final class ReleaseTrackedPayload implements EventPayload {

    private static final long WAIT_SECONDS = 10;

    private final EventPayload delegate;
    private final AtomicInteger closes = new AtomicInteger();
    private final CountDownLatch released = new CountDownLatch(1);

    private ReleaseTrackedPayload(EventPayload delegate) {
        this.delegate = delegate;
    }

    /**
     * Publishes {@code payload} with the asynchronous {@code publish} and waits, for a bounded time,
     * for the first release.
     *
     * @param engine     the engine whose bus delivers
     * @param descriptor the descriptor to publish
     * @param payload    the payload to hand over
     * @return the tracking payload; {@link #closes()} is {@code 0} when nothing released it in time
     * @throws InterruptedException if the wait is interrupted
     */
    public static ReleaseTrackedPayload publishAndAwaitRelease(EventEngine engine, EventDescriptor descriptor,
                                                               EventPayload payload) throws InterruptedException {
        ReleaseTrackedPayload tracked = new ReleaseTrackedPayload(payload);
        engine.bus().publish(descriptor, tracked);
        tracked.released.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return tracked;
    }

    /** @return how many times the payload was closed */
    public int closes() {
        return closes.get();
    }

    @Override
    public MemorySegment segment() {
        return delegate.segment();
    }

    @Override
    public int length() {
        return delegate.length();
    }

    @Override
    public void retain() {
        delegate.retain();
    }

    @Override
    public void close() {
        closes.incrementAndGet();
        released.countDown();
        delegate.close();
    }

    @Override
    public int refCount() {
        return delegate.refCount();
    }

    @Override
    public boolean isAlive() {
        return delegate.isAlive();
    }
}
