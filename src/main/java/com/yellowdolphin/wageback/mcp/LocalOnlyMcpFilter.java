package com.yellowdolphin.wageback.mcp;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

// MCP 서버(/mcp, /sse)는 인증이 없고 Origin 을 검사하지 않는다 (Spring AI 문서). 그래서 켜도 이 PC 에서 온 요청만 받는다:
// 1) 보낸 곳이 루프백(127.0.0.1 · ::1)이 아니면 403
// 2) 프록시 · 터널을 거친 표시(X-Forwarded-For · Forwarded · X-Real-IP 등)가 있거나 Host 가 localhost 가 아니면 403
//    (ngrok 같은 이 PC 의 터널은 루프백으로 들어오지만 Host 가 밖 이름이다)
// 3) 브라우저가 Origin 을 붙였는데 localhost 가 아니면 403 (DNS 리바인딩 막기)
// 길 판단은 Spring 이 길을 고를 때와 같게 한다: 퍼센트 풀기 · 「;」 뒤 떼기 · 겹친 / 합치기 · 대소문자 무시
// (12-02 보안 검토: 날 주소로 보면 /mcp;x · /%6Dcp 가 검사를 건너뛰고 MCP 가 열렸다)
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1) // 보안 헤더 필터(HIGHEST_PRECEDENCE) 다음: 403 에도 보안 헤더가 붙는다
public class LocalOnlyMcpFilter extends OncePerRequestFilter {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    private static final List<String> PROXY_HEADERS = List.of("X-Forwarded-For", "Forwarded", "X-Real-IP", "CF-Connecting-IP", "True-Client-IP",
            "X-Forwarded-Host", "X-Original-Forwarded-For");
    private static final UrlPathHelper PATHS = new UrlPathHelper();

    static {
        PATHS.setUrlDecode(true);
        PATHS.setRemoveSemicolonContent(true);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = PATHS.getPathWithinApplication(request).replaceAll("/{2,}", "/").toLowerCase(Locale.ROOT);
        return !(path.startsWith("/mcp") || path.startsWith("/sse"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        boolean proxied = PROXY_HEADERS.stream().anyMatch(h -> request.getHeader(h) != null);
        if (proxied || !localHost(request.getHeader("Host")) || !allowed(request.getRemoteAddr(), request.getHeader("Origin"), null)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }

    // Host: localhost:8797 · 127.0.0.1 · [::1]:8797 만
    static boolean localHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.strip().toLowerCase(Locale.ROOT);
        h = h.startsWith("[") ? h.substring(0, h.indexOf(']') + 1) : h.replaceAll(":\\d+$", "");
        return LOCAL_HOSTS.contains(h);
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
            return host != null && LOCAL_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
