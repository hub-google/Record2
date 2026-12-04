package com.hubgoogle.record2;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Copies a selected document; success is returned only after both streams close. */
final class ExportCopy {
    private ExportCopy() {}

    interface Open<T> {
        T open() throws IOException;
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
