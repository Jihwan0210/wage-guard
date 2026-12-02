package com.yellowdolphin.wageback.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;

import com.yellowdolphin.wageback.calculation.CalculationController;
import com.yellowdolphin.wageback.calculation.CalculationRequest;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 서버를 실제로 켜고(WAGE_MCP=true, 키 없음) MCP Java 클라이언트로 붙어 tools/list · tools/call 을 해 본다
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "WAGE_MCP=true")
class McpServerTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    int port;

    McpSyncClient client() {
        McpSyncClient c = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp").build()).build();
        c.initialize();
        return c;
    }

    static String text(McpSchema.CallToolResult r) {
        return ((McpSchema.TextContent) r.content().get(0)).text();
    }

    @Test
    void 도구_세_개가_보이고_계산_결과는_화면_계산_엔진과_같다() throws Exception {
        try (McpSyncClient c = client()) {
            assertThat(c.listTools().tools().stream().map(McpSchema.Tool::name)).containsExactlyInAnyOrder("calculateUnpaidWages", "searchLaw",
                    "getArticle");

            JsonNode request;
            try (InputStream in = new ClassPathResource("cases/team-01-monthly-overtime-severance.json").getInputStream()) {
                request = JSON.readTree(in).path("request");
            }
            McpSchema.CallToolResult r = c.callTool(new McpSchema.CallToolRequest("calculateUnpaidWages",
                    Map.of("requestJson", JSON.writeValueAsString(request))));
            assertThat(r.isError()).as(text(r)).isNotEqualTo(Boolean.TRUE);
            JsonNode viaMcp = JSON.readTree(text(r));
            assertThat(viaMcp.isObject()).as("계산 결과는 JSON 객체 그대로 (글로 한 번 더 싸지 않음)").isTrue();
            JsonNode direct = JSON.readTree(new CalculationController(JSON).create(JSON.treeToValue(request, CalculationRequest.class)));
            assertThat(viaMcp.path("summary")).isEqualTo(direct.path("summary"));
            assertThat(viaMcp.path("items").size()).isEqualTo(direct.path("items").size());
            for (int i = 0; i < direct.path("items").size(); i++) {
                assertThat(viaMcp.path("items").get(i).path("amount")).isEqualTo(direct.path("items").get(i).path("amount"));
            }
        }
    }

    @Test
    void 잘못된_계산_요청은_오류_글로_돌려준다() {
        try (McpSyncClient c = client()) {
            for (String bad : new String[] { "{없음", "{}" }) {
                McpSchema.CallToolResult r = c.callTool(new McpSchema.CallToolRequest("calculateUnpaidWages", Map.of("requestJson", bad)));
                assertThat(r.isError()).as(bad).isTrue(); // 클라이언트가 성공으로 착각하지 않게 MCP 오류 표시
                assertThat(text(r)).as(bad).contains("확인해 주세요");
            }
            McpSchema.CallToolResult none = c.callTool(new McpSchema.CallToolRequest("getArticle", Map.of("id", "없는 법 제1조")));
            assertThat(none.isError()).isTrue();
        }
    }

    @Test
    void 조문_검색과_원문_조회() {
        try (McpSyncClient c = client()) {
            String found = text(c.callTool(new McpSchema.CallToolRequest("searchLaw", Map.of("query", "야근수당은 얼마나 더 받아요", "k", 3))));
            assertThat(found).contains("\"method\":\"hashing\"").contains("\"trusted\":false").contains("근로기준법 제56조 제1항");
            String article = text(c.callTool(new McpSchema.CallToolRequest("getArticle", Map.of("id", "최저임금법 제6조 제1항"))));
            assertThat(article).contains("최저임금액 이상의 임금을 지급하여야 한다").contains("law.go.kr");
        }
    }

    @Test
    void 브라우저_Origin_이_밖이면_막는다() throws Exception {
        HttpResponse<String> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .header("Origin", "https://evil.example").header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(403);
    }

    // 보안 검토 12-02: 필터가 날 주소(getRequestURI)로 /mcp 를 가려서 /mcp;x · /%6Dcp 로 쓰면 검사를 건너뛰고 MCP 가 열렸다
    @Test
    void 경로를_바꿔_써도_검사를_건너뛰지_못한다() throws Exception {
        for (String path : new String[] { "/mcp;x", "/%6Dcp", "/mcp/", "//mcp" }) {
            HttpResponse<String> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .header("Origin", "https://evil.example").header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).as(path).isEqualTo(403);
        }
    }

    static int filtered(String uri, String remote, Map<String, String> headers) throws Exception {
        org.springframework.mock.web.MockHttpServletRequest req = new org.springframework.mock.web.MockHttpServletRequest("POST", uri);
        req.setRemoteAddr(remote);
        req.addHeader("Host", "localhost:8080");
        headers.forEach((k, v) -> {
            req.removeHeader(k);
            req.addHeader(k, v);
        });
        org.springframework.mock.web.MockHttpServletResponse res = new org.springframework.mock.web.MockHttpServletResponse();
        new LocalOnlyMcpFilter().doFilter(req, res, new org.springframework.mock.web.MockFilterChain());
        return res.getStatus();
    }

    @Test
    void 밖에서_오거나_터널_프록시를_거친_요청은_경로_모양과_상관없이_막는다() throws Exception {
        assertThat(filtered("/mcp", "127.0.0.1", Map.of())).isEqualTo(200);
        assertThat(filtered("/api/v1/health", "10.0.0.5", Map.of())).isEqualTo(200); // MCP 가 아닌 길은 그대로
        for (String uri : new String[] { "/mcp", "/mcp;x", "/%6Dcp", "/MCP", "/sse" }) {
            assertThat(filtered(uri, "10.0.0.5", Map.of())).as(uri).isEqualTo(403);
        }
        for (String h : new String[] { "X-Forwarded-For", "Forwarded", "X-Real-IP", "CF-Connecting-IP", "X-Forwarded-Host" }) {
            assertThat(filtered("/mcp", "127.0.0.1", Map.of(h, "203.0.113.5"))).as(h).isEqualTo(403);
        }
        // 이 PC 의 터널(ngrok 등)은 루프백으로 들어오지만 Host 가 밖 이름이다
        assertThat(filtered("/mcp", "127.0.0.1", Map.of("Host", "abc.ngrok.example"))).isEqualTo(403);
        assertThat(filtered("/mcp", "::1", Map.of("Host", "[::1]:8797"))).isEqualTo(200);
    }

    @Test
    void 운영_설정에서_MCP_를_켜면_서버가_켜지지_않는다() {
        org.springframework.mock.env.MockEnvironment prod = new org.springframework.mock.env.MockEnvironment();
        prod.setActiveProfiles("prod");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> McpConfig.refuseProd(prod));
        McpConfig.refuseProd(new org.springframework.mock.env.MockEnvironment()); // 로컬은 됨
    }

    @Test
    void 루프백이_아니거나_프록시를_거치면_막는다() {
        assertThat(LocalOnlyMcpFilter.allowed("127.0.0.1", null, null)).isTrue();
        assertThat(LocalOnlyMcpFilter.allowed("0:0:0:0:0:0:0:1", "http://localhost:6274", null)).isTrue();
        assertThat(LocalOnlyMcpFilter.allowed("192.168.0.7", null, null)).isFalse();
        assertThat(LocalOnlyMcpFilter.allowed("127.0.0.1", null, "203.0.113.5")).isFalse();
        assertThat(LocalOnlyMcpFilter.allowed("127.0.0.1", "http://localhost.evil.example", null)).isFalse();
        assertThat(LocalOnlyMcpFilter.allowed("127.0.0.1", "not a url", null)).isFalse();
    }
}
