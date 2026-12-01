package com.yellowdolphin.wageback.common.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

// 가짜 Anthropic Messages 서버로 Spring AI AnthropicChatModel 의 요청 모양 · 응답 읽기 · 오류 상태 · 시간 초과를 시험한다
class AnthropicLlmClientTest {

    // 실제 POST /v1/messages 응답 모양
    private static final String OK = """
            {"id":"msg_1","type":"message","role":"assistant","model":"test-model","content":[{"type":"text","text":"답"}],
             "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":5,"output_tokens":1}}""";

    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private HttpServer server;

    private LlmClient client(int status, long delayMillis, int timeoutSeconds) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", ex -> {
            keys.add(ex.getRequestHeaders().getFirst("x-api-key"));
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] out = (status == 200 ? OK : "{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"x\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        return LlmConfig.claude(" c1 ", "test-model", timeoutSeconds, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void 시스템_문장과_질문을_보내고_글을_읽는다_샘플링_값은_보내지_않는다() throws IOException {
        LlmClient c = client(200, 0, 5);
        assertThat(c.ask("시스템", "질문", null)).isEqualTo("답");
        assertThat(keys).containsExactly("c1");
        assertThat(bodies.get(0)).contains("\"model\":\"test-model\"").contains("시스템").contains("질문")
                .doesNotContain("\"temperature\"").doesNotContain("\"top_p\"").doesNotContain("\"top_k\"");
    }

    @Test
    void PDF_첨부는_document_블록으로_보낸다() throws IOException {
        LlmClient c = client(200, 0, 5);
        assertThat(c.ask("s", "p", new LlmClient.Attachment("application/pdf", new byte[] { 1, 2, 3 }))).isEqualTo("답");
        assertThat(bodies.get(0)).contains("\"type\":\"document\"").contains("AQID");
    }

    @Test
    void 한도_429는_상태를_담은_LlmException_SDK_재시도는_없다() throws IOException {
        LlmClient c = client(429, 0, 5);
        assertThatThrownBy(() -> c.ask("s", "p", null)).isInstanceOfSatisfying(LlmException.class, e -> assertThat(e.status()).isEqualTo(429));
        assertThat(bodies).hasSize(1);
    }

    @Test
    void 시간을_넘기면_LlmException() throws IOException {
        LlmClient c = client(200, 3000, 1);
        assertThatThrownBy(() -> c.ask("s", "p", null)).isInstanceOf(LlmException.class);
    }

    static class Tools {
        @org.springframework.ai.tool.annotation.Tool(name = "getArticle", description = "조문 원문")
        public String getArticle(String id) {
            return id;
        }
    }

    @Test
    void 도구를_넘기면_요청에_도구_정의가_들어간다() throws IOException {
        LlmClient c = client(200, 0, 5);
        assertThat(c.ask("s", "p", null, List.of(new Tools()))).isEqualTo("답");
        assertThat(bodies.get(0)).contains("\"tools\"").contains("\"name\":\"getArticle\"").contains("input_schema");
    }
}
