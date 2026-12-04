package com.hubgoogle.record2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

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

    public static void main(String[] args) throws IOException {
        for (int i = 0; i < PAYLOAD.length; i++) PAYLOAD[i] = (byte) (i * 31);
        succeedsOnlyAfterClose();
        failsIfProviderCloseFails();
        closesSourceIfProviderOpenFails();
        System.out.println("PASS: export bytes, destination close failure and open failure");
    }
}
