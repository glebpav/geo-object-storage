package io.geostore.region.adapter.web;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class ObservedResponse {
    private ObservedResponse() {}

    static void transfer(
            InputStream input,
            OutputStream output,
            long length,
            Runnable served
    ) throws IOException {
        if (length > 0) {
            byte[] first = input.readNBytes((int) Math.min(
                    length,
                    8192
            ));
            if (first.length == 0) throw new EOFException("Representation ended before first byte");
            output.write(first);
        }
        served.run();
        input.transferTo(output);
    }
}
