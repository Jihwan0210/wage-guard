package com.yellowdolphin.wageback.explanation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.core.io.ClassPathResource;

import com.yellowdolphin.wageback.calculation.CalculationController;
import com.yellowdolphin.wageback.calculation.CalculationRequest;
import com.yellowdolphin.wageback.common.Words;
import com.yellowdolphin.wageback.common.llm.LlmClient;
import com.yellowdolphin.wageback.common.llm.SpringAiLlmClient;
import com.yellowdolphin.wageback.common.llm.ToolLoopLimitException;
import com.yellowdolphin.wageback.law.LawLibrary;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 실제 계산 엔진 결과(team-01: 연장근로 · 퇴직금)로 근거 조문 · 도구 호출 · 금액 불변을 시험한다
class ExplanationToolsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final LawLibrary LIB = new LawLibrary();
    static String id, result;

    @BeforeAll
    static void calculate() throws IOException {
        try (InputStream in = new ClassPathResource("cases/team-01-monthly-overtime-severance.json").getInputStream()) {
            CalculationRequest req = JSON.treeToValue(JSON.readTree(in).path("request"), CalculationRequest.class);
            result = new CalculationController(JSON).create(req);
            id = JSON.readTree(result).path("id").asString();
        }
    }

    static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    // 항상 숫자를 섞어 답하는 가짜 → 고정 문장으로 끝난다
    static final LlmClient NUMBERS = (s, p, f) -> "{\"items\":[],\"summary\":\"100만원\"}";

    @Test
    void 근거_조문은_고정표_조문을_원문에서_서버가_붙인다() {
        var e = new ExplanationService(NUMBERS, JSON, LIB).explain(result, "ko");
        assertThat(e.fallback()).isTrue();
        JsonNode items = JSON.readTree(result).path("items");
        for (int i = 0; i < items.size(); i++) {
            var src = e.items().get(i).sources();
            assertThat(src).as(items.get(i).path("code").asString()).hasSize(items.get(i).path("legalBasis").size());
            for (var s : src) {
                assertThat(s.line()).isEqualTo(LIB.get(s.id()).orElseThrow().firstSentence());
                assertThat(s.url()).startsWith("https://www.law.go.kr/");
            }
        }
        var overtime = e.items().stream().filter(x -> x.code().equals("OVERTIME")).findFirst().orElseThrow();
        assertThat(overtime.sources().get(0).id()).isEqualTo("근로기준법 제56조 제1항");
        assertThat(overtime.sources().get(0).line()).startsWith("사용자는 연장근로").contains("100분의 50 이상을 가산");
    }

    @Test
    void AI_에게_근거_조문_id_와_도구를_넘기고_금액은_넘기지_않는다() {
        List<String> prompts = new ArrayList<>();
        List<Object> seenTools = new ArrayList<>();
        LlmClient spy = new LlmClient() {
            @Override
            public String ask(String system, String prompt, Attachment file) {
                throw new AssertionError("도구를 받는 ask 를 불러야 한다");
            }

            @Override
            public String ask(String system, String prompt, Attachment file, List<Object> tools) {
                prompts.add(prompt);
                seenTools.addAll(tools);
                return "{}";
            }
        };
        new ExplanationService(spy, JSON, LIB).explain(result, "ko");
        assertThat(prompts.get(0)).contains("\"basisIds\":[\"근로기준법 제56조 제1항\"]");
        JSON.readTree(result).path("items").forEach(it -> {
            if (it.path("amount").asLong(0) >= 1000) {
                assertThat(prompts.get(0)).doesNotContain(String.valueOf(it.path("amount").asLong()));
            }
        });
        // 도구는 첫 시도에만 준다 (재시도는 숫자 문제를 고치는 것이라 도구 왕복이 필요 없고, 비용 · 시간만 는다)
        assertThat(prompts).hasSize(3);
        assertThat(seenTools).hasSize(1).allMatch(t -> t instanceof ExplanationTools);
    }

    @Test
    void 도구는_이번_계산의_근거만_읽고_네_번까지() {
        ExplanationTools t = new ExplanationTools(LIB, Map.of("OVERTIME", List.of("근로기준법 제56조 제1항")));
        assertThat(t.getItemBasis("OVERTIME")).containsExactly(Map.of("id", "근로기준법 제56조 제1항", "title", "연장ㆍ야간 및 휴일 근로"));
        assertThat(t.getArticle("근로기준법 제56조 제1항").get("text")).startsWith("① 사용자는 연장근로");
        assertThat(t.getArticle("근로기준법 제23조 제1항")).containsKey("error"); // 이번 근거가 아님
        assertThat(t.getItemBasis("SEVERANCE")).isEmpty();
        assertThat(t.getArticle("근로기준법 제56조 제1항")).containsEntry("error", "도구 호출 한도를 넘었어요. 지금까지 읽은 것으로 답하세요.");
        assertThat(t.calls()).hasSize(5);
    }

    @Test
    void 도구를_마구_부르고_숫자를_섞어도_금액은_계산_엔진_그대로이고_저장된_결과는_안_바뀐다() throws Exception {
        String before = sha(CalculationController.find(id));
        AtomicInteger n = new AtomicInteger();
        LlmClient wild = new LlmClient() {
            @Override
            public String ask(String system, String prompt, Attachment file) {
                return ask(system, prompt, file, List.of());
            }

            @Override
            public String ask(String system, String prompt, Attachment file, List<Object> tools) {
                if (!tools.isEmpty()) {
                    ExplanationTools t = (ExplanationTools) tools.get(0);
                    for (int i = 0; i < 10; i++) {
                        t.getArticle("근로기준법 제56조 제1항");
                        t.getItemBasis("OVERTIME");
                    }
                }
                // 처음 두 번은 숫자를 넣고, 세 번째는 자리표시자만
                JsonNode r = JSON.readTree(result);
                StringBuilder items = new StringBuilder();
                java.util.Map<String, Integer> seen = new java.util.HashMap<>();
                for (JsonNode it : r.path("items")) {
                    String code = it.path("code").asString();
                    int k = seen.merge(code, 1, Integer::sum);
                    String key = k == 1 ? code : code + "_" + k;
                    String text = n.get() < 2 ? "999,999원을 받아요." : (it.path("amount").isNumber() ? "{{" + key + ".amount}}이에요." : "정보가 없어요.");
                    items.append(items.isEmpty() ? "" : ",").append("{\"key\":\"").append(key).append("\",\"text\":\"").append(text).append("\"}");
                }
                n.incrementAndGet();
                return "{\"items\":[" + items + "],\"summary\":\"모두 {{TOTAL.unpaid}}이에요.\"}";
            }
        };
        var e = new ExplanationService(wild, JSON, LIB).explain(result, "ko");
        assertThat(n.get()).isEqualTo(3);
        assertThat(e.fallback()).isFalse();
        JsonNode r = JSON.readTree(result);
        for (int i = 0; i < r.path("items").size(); i++) {
            JsonNode it = r.path("items").get(i);
            if (it.path("amount").isNumber()) {
                assertThat(e.items().get(i).text()).isEqualTo(Words.won(it.path("amount").asLong(), "ko") + "이에요.");
            }
            assertThat(e.items().get(i).text()).doesNotContain("999,999");
        }
        assertThat(e.summary()).isEqualTo("모두 " + Words.won(r.path("summary").path("totalUnpaid").asLong(), "ko") + "이에요.");
        assertThat(sha(CalculationController.find(id))).isEqualTo(before);
    }

    // Spring AI 가 실제로 @Tool 메서드를 실행하는지: 첫 답에서 getArticle 을 부르는 가짜 ChatModel → ChatClient 가 도구를 돌려 결과를 다시 보낸다
    @Test
    void Spring_AI_ChatClient_가_도구를_실행하고_결과를_모델에_돌려준다() {
        List<Prompt> prompts = new ArrayList<>();
        ChatModel scripted = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                prompts.add(prompt);
                if (prompts.size() == 1) {
                    var call = new AssistantMessage.ToolCall("t1", "function", "getArticle", "{\"id\":\"근로기준법 제56조 제1항\"}");
                    return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(call)).build())));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("{}"))));
            }

            // 실제 공급사 ChatModel 처럼 도구를 받는 옵션 (ChatClient 의 ToolCallingAdvisor 가 이것을 본다)
            @Override
            public ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatOptions getDefaultOptions() {
                return getOptions();
            }
        };
        new ExplanationService(new SpringAiLlmClient("scripted", scripted, scripted, true), JSON, LIB).explain(result, "ko");
        assertThat(prompts.size()).isGreaterThanOrEqualTo(2);
        List<Message> second = prompts.get(1).getInstructions();
        ToolResponseMessage tool = (ToolResponseMessage) second.stream().filter(m -> m instanceof ToolResponseMessage).findFirst().orElseThrow();
        assertThat(tool.getResponses().get(0).name()).isEqualTo("getArticle");
        assertThat(tool.getResponses().get(0).responseData()).contains("사용자는 연장근로");
    }

    // 늘 도구만 부르는 가짜 ChatModel (도구 반복 상한 시험용). calls: 모델이 불린 횟수
    static ChatModel alwaysTool(AtomicInteger calls) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                calls.incrementAndGet();
                var call = new AssistantMessage.ToolCall("t" + calls.get(), "function", "getArticle", "{\"id\":\"근로기준법 제56조 제1항\"}");
                return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(call)).build())));
            }

            @Override
            public ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatOptions getDefaultOptions() {
                return getOptions();
            }
        };
    }

    // Spring AI 의 도구 반복에는 상한이 없다. 도구 결과가 「한도 넘음」이어도 모델이 계속 부르면 끝나지 않는다 → 모델 왕복 수로 끊는다
    @Test
    void 도구만_계속_부르는_모델은_왕복_상한에서_끊긴다() {
        AtomicInteger calls = new AtomicInteger();
        ChatModel m = alwaysTool(calls);
        ExplanationTools t = new ExplanationTools(LIB, Map.of("OVERTIME", List.of("근로기준법 제56조 제1항")));
        org.junit.jupiter.api.Assertions.assertThrows(ToolLoopLimitException.class,
                () -> new SpringAiLlmClient("loop", m, m, true).ask("s", "p", null, List.of(t)));
        assertThat(calls.get()).isEqualTo(SpringAiLlmClient.MAX_MODEL_ROUNDS);
    }

    @Test
    void 도구만_부르는_모델로_해설하면_끝나고_금액은_고정_문장의_엔진_금액() {
        AtomicInteger calls = new AtomicInteger();
        ChatModel m = alwaysTool(calls);
        var e = new ExplanationService(new SpringAiLlmClient("loop", m, m, true), JSON, LIB).explain(result, "ko");
        assertThat(e.fallback()).isTrue();
        // 첫 시도 상한 + 도구 없는 재시도 두 번 (모델 한 번씩)
        assertThat(calls.get()).isLessThanOrEqualTo(SpringAiLlmClient.MAX_MODEL_ROUNDS + ExplanationService.MAX_TRIES - 1);
        JsonNode r = JSON.readTree(result);
        assertThat(e.summary()).contains(Words.won(r.path("summary").path("totalUnpaid").asLong(), "ko"));
    }

    // 항목마다 같은 글(text)을 넣은 답. text 안의 {AMOUNT} 는 그 항목의 금액 자리표시자
    static String answer(String text) {
        StringBuilder items = new StringBuilder();
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        for (JsonNode it : JSON.readTree(result).path("items")) {
            String code = it.path("code").asString();
            int k = seen.merge(code, 1, Integer::sum);
            String key = k == 1 ? code : code + "_" + k;
            String t = text.replace("{AMOUNT}", it.path("amount").isNumber() ? "{{" + key + ".amount}}" : "");
            items.append(items.isEmpty() ? "" : ",").append("{\"key\":\"").append(key).append("\",\"text\":\"").append(t).append("\"}");
        }
        return "{\"items\":[" + items + "],\"summary\":\"모두 {{TOTAL.unpaid}}이에요.\"}";
    }

    // 숫자 검사는 0-9 만이 아니다: 전각 숫자, 한글 · 영어 · 베트남어로 쓴 비율 · 배수도 원문 밖 숫자다
    @Test
    void 글자로_쓴_숫자도_원문_밖_숫자로_보고_버린다() {
        List<String> bad = List.of("{AMOUNT}이고 시급의 백분의 오십을 더 받아요.", "{AMOUNT}이고 오십 퍼센트를 더 받아요.", "{AMOUNT}이고 ５０을 더 받아요.",
                "{AMOUNT}이고 반 배를 더 받아요.", "{AMOUNT}이고 한 배 반을 받아요.", "{AMOUNT}, fifty percent more.", "{AMOUNT}, thêm năm mươi phần trăm.",
                "{AMOUNT}이고 열 시간 일했어요.", "{AMOUNT}이고 삼 개월 치예요.");
        for (String text : bad) {
            LlmClient c = (s, p, f) -> answer(text);
            assertThat(new ExplanationService(c, JSON, LIB).explain(result, "ko").fallback()).as(text).isTrue();
        }
        // 대조군: 숫자 없는 같은 모양의 답은 그대로 쓴다 (검사가 모든 답을 버리는 것이 아님)
        LlmClient clean = (s, p, f) -> answer("받아야 할 돈은 {AMOUNT}이에요. 일한 시간만큼 더 얹어 받아요.");
        assertThat(new ExplanationService(clean, JSON, LIB).explain(result, "ko").fallback()).isFalse();
    }

    // 처음 한 번은 AI 에 닿았고 재시도에서 공급사가 실패하면, 503 이 아니라 고정 문장 (계산 결과만으로 만들 수 있다)
    @Test
    void 재시도_중_LLM_실패는_고정_문장() {
        AtomicInteger n = new AtomicInteger();
        LlmClient flaky = (s, p, f) -> {
            if (n.getAndIncrement() == 0) {
                return "{\"items\":[],\"summary\":\"100만원\"}";
            }
            throw new com.yellowdolphin.wageback.common.llm.LlmException("LLM 응답 오류 429", 429);
        };
        assertThat(new ExplanationService(flaky, JSON, LIB).explain(result, "ko").fallback()).isTrue();
    }
}
