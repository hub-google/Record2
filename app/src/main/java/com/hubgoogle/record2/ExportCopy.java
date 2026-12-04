package com.hubgoogle.record2;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Copies a selected document; success is returned only after both streams close. */
final class ExportCopy {
    private ExportCopy() {}

    interface Open<T> {
        T open() throws IOException;
    }

    interface Completion {
        void finish(Exception failure);
    }

    /** Serializes exports, even if the initiating Activity is recreated. */
    static final class Queue {
        private final Executor worker;
        private final AtomicBoolean busy = new AtomicBoolean();

        Queue(Executor worker) { this.worker = worker; }

        boolean isBusy() { return busy.get(); }

        boolean start(Open<InputStream> source, Open<OutputStream> destination, Completion done) {
            if (!busy.compareAndSet(false, true)) return false;
            try {
                worker.execute(() -> {
                    Exception failure = null;
                    try {
                        copy(source, destination);
                    } catch (Exception exception) {
                        failure = exception;
                    } finally {
                        busy.set(false);
                    }
                    done.finish(failure);
                });
            } catch (RuntimeException rejected) {
                busy.set(false);
                throw rejected;
            }
            return true;
        }
    }

    static void copy(Open<InputStream> source, Open<OutputStream> destination) throws IOException {
        try (InputStream input = source.open(); OutputStream output = destination.open()) {
            if (output == null) throw new IOException("無法建立匯出檔案");
            byte[] bytes = new byte[16 * 1024];
            int size;
            while ((size = input.read(bytes)) != -1) output.write(bytes, 0, size);
            output.flush();
        }
    }
}
