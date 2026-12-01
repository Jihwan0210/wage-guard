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
            JsonNode viaMcp = JSON.readTree(JSON.readTree(text(r)).isString() ? JSON.readTree(text(r)).asString() : text(r));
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
            assertThat(text(c.callTool(new McpSchema.CallToolRequest("calculateUnpaidWages", Map.of("requestJson", "{없음"))))).contains("error");
            assertThat(text(c.callTool(new McpSchema.CallToolRequest("calculateUnpaidWages", Map.of("requestJson", "{}"))))).contains("error");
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
