package io.geostore.region.adapter.web;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class BrowserEncoding {
    private BrowserEncoding() {}

    static boolean sendGzip(
        String accept,
        String profile
    ) {
        if (accept == null || accept.isBlank()) {
            return false;
        }
        Map<String, Double> weights = new HashMap<>();
        for (String token : accept.toLowerCase(Locale.ROOT).split(",")) {
            var parts = token.trim().split(
                ";",
                -1
            );
            var name = parts[0].strip();
            double quality = 1.0;
            if (parts.length > 1) {
                String value = parts[1].strip();
                if (parts.length != 2 || !value.matches("q=(0(\\.[0-9]{0,3})?|1(\\.0{0,3})?)")) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Malformed encoding quality"
                    );
                }
                quality = Double.parseDouble(value.substring(2));
            }
            weights.merge(
                name,
                quality,
                Math::max
            );
        }
        double any = weights.getOrDefault(
            "*",
            -1d
        );
        double gzip = "GZIP".equals(profile) ? weights.getOrDefault(
            "gzip",
            Math.max(
                0d,
                any
            )
        ) : 0d;
        double identity = weights.getOrDefault(
            "identity",
            any == 0d ? 0d : 1d
        );
        if (gzip > 0 && gzip >= identity) {
            return true;
        }
        if (identity > 0) {
            return false;
        }
        throw new ResponseStatusException(
            HttpStatus.NOT_ACCEPTABLE,
            "No acceptable representation encoding"
        );
    }
}
