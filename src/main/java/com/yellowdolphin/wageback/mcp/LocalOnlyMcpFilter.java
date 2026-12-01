package com.yellowdolphin.wageback.mcp;

import java.io.IOException;
import java.net.URI;
import java.util.Set;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

// MCP 서버(/mcp, /sse)는 인증이 없고 Origin 을 검사하지 않는다 (Spring AI 문서). 그래서 켜도 이 PC 에서 온 요청만 받는다:
// 1) 보낸 곳이 루프백(127.0.0.1 · ::1)이 아니면 403  2) 브라우저가 Origin 을 붙였는데 localhost 가 아니면 403 (DNS 리바인딩 막기)
// 3) X-Forwarded-For 가 붙어 있으면 앞단 프록시를 거친 요청이라 403
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyMcpFilter extends OncePerRequestFilter {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !(path.equals("/mcp") || path.startsWith("/mcp/") || path.equals("/sse") || path.startsWith("/sse/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        if (!allowed(request.getRemoteAddr(), request.getHeader("Origin"), request.getHeader("X-Forwarded-For"))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean allowed(String remote, String origin, String forwardedFor) {
        if (remote == null || !LOOPBACK.contains(remote) || forwardedFor != null) {
            return false;
        }
        if (origin == null || origin.isBlank()) {
            return true; // 브라우저가 아닌 MCP 클라이언트 (Claude Code 등)
        }
        try {
            String host = URI.create(origin.strip()).getHost();
            return host != null && LOCAL_HOSTS.contains(host.toLowerCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
