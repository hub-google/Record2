package com.hubgoogle.record2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class ExportCopyTest {
    private static final byte[] PAYLOAD = new byte[42_123];

    private static final class Source extends ByteArrayInputStream {
        boolean closed;
        Source() { super(PAYLOAD); }
        @Override public void close() { closed = true; }
    }

    private static final class Destination extends ByteArrayOutputStream {
        boolean closed;
        final boolean failClose;
        Destination(boolean failClose) { this.failClose = failClose; }
        @Override public void close() throws IOException {
            closed = true;
            if (failClose) throw new IOException("document commit failed");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void succeedsOnlyAfterClose() throws IOException {
        Source input = new Source();
        Destination provider = new Destination(false);
        ExportCopy.copy(() -> input, () -> provider);
        require(input.closed && provider.closed, "copy returned before streams closed");
        require(Arrays.equals(PAYLOAD, provider.toByteArray()), "exported bytes changed");
    }

    private static void failsIfProviderCloseFails() {
        Source input = new Source();
        Destination provider = new Destination(true);
        try {
            ExportCopy.copy(() -> input, () -> provider);
            throw new AssertionError("failed provider close was reported as success");
        } catch (IOException error) {
            require("document commit failed".equals(error.getMessage()), "wrong error: " + error);
        }
        require(input.closed && provider.closed, "failed provider must not leak the source");
    }

    private static void closesSourceIfProviderOpenFails() {
        Source input = new Source();
        try {
            ExportCopy.copy(() -> input, () -> { throw new IOException("provider unavailable"); });
            throw new AssertionError("failed provider open was reported as success");
        } catch (IOException error) {
            require("provider unavailable".equals(error.getMessage()), "wrong error: " + error);
        }
        require(input.closed, "failed provider open must close source");
    }

    private static void slowProviderDoesNotBlockCaller(boolean failClose) throws Exception {
        Thread caller = Thread.currentThread();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch allowClose = new CountDownLatch(1);
        ArrayBlockingQueue<Optional<Exception>> results = new ArrayBlockingQueue<>(1);
        ExportCopy.Queue queue = new ExportCopy.Queue(worker);
        byte[] payload = new byte[12 * 1024 * 1024 + 42];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31);
        ByteArrayOutputStream target = new ByteArrayOutputStream() {
            @Override public void close() throws IOException {
                closing.countDown();
                try {
                    if (!allowClose.await(5, TimeUnit.SECONDS)) throw new IOException("test did not release provider");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IOException(exception);
                }
                if (failClose) throw new IOException("document commit failed");
            }
        };
        try {
            require(queue.start(() -> {
                require(Thread.currentThread() != caller, "source opened on calling thread");
                return new ByteArrayInputStream(payload);
            }, () -> {
                require(Thread.currentThread() != caller, "provider opened on calling thread");
                return target;
            }, failure -> results.add(Optional.ofNullable(failure))), "first copy not accepted");
            require(closing.await(5, TimeUnit.SECONDS), "provider did not reach blocked close");
            require(queue.isBusy(), "provider has not finished committing");
            require(results.isEmpty(), "export reported completion before provider closed");
            require(!queue.start(Source::new, () -> new Destination(false),
                    ignored -> { throw new AssertionError("duplicate export ran"); }),
                    "second export was accepted while the first was unfinished");
            allowClose.countDown();
            Optional<Exception> result = results.poll(5, TimeUnit.SECONDS);
            require(result != null, "completion was not reported");
            if (failClose) {
                require(result.isPresent() && "document commit failed".equals(result.get().getMessage()),
                        "provider close failure was lost");
            } else {
                require(result.isEmpty(), "unexpected provider failure: " + result);
                require(Arrays.equals(payload, target.toByteArray()), "large export differed from source");
            }
            require(queue.start(Source::new, () -> new Destination(false),
                    failure -> results.add(Optional.ofNullable(failure))), "next copy not accepted");
            result = results.poll(5, TimeUnit.SECONDS);
            require(result != null && result.isEmpty(), "next export did not finish successfully");
        } finally {
            allowClose.countDown();
            worker.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < PAYLOAD.length; i++) PAYLOAD[i] = (byte) (i * 31);
        succeedsOnlyAfterClose();
        failsIfProviderCloseFails();
        closesSourceIfProviderOpenFails();
        slowProviderDoesNotBlockCaller(false);
        slowProviderDoesNotBlockCaller(true);
        System.out.println("PASS: 12 MiB export runs off caller thread, matches bytes, waits for provider close, rejects duplicates, and can retry after failure");
    }
}
