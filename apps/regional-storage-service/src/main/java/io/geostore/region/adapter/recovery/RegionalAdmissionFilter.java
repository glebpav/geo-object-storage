package io.geostore.region.adapter.recovery;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RegionalAdmissionFilter extends OncePerRequestFilter {
    private final RegionalGate regionalGate;

    public RegionalAdmissionFilter(RegionalGate regionalGate) {
        this.regionalGate = regionalGate;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/")
                || request.getMethod().equals("OPTIONS");
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain chain
    )
            throws ServletException, IOException {
        boolean ready;
        try {
            ready = regionalGate.serving();
        } catch (DataAccessException unavailable) {
            ready = false;
        }
        if (!ready) {
            response.setStatus(503);
            response.setHeader(
                "Retry-After",
                "1"
            );
            response.setHeader(
                "Cache-Control",
                "no-store"
            );
            return;
        }
        chain.doFilter(
            request,
            response
        );
    }
}
