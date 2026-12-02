package com.yellowdolphin.wageback.common.llm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import com.anthropic.models.messages.OutputConfig;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;

// 어느 LLM 을 쓸지 고른다. 키는 환경변수나 llm-keys.properties (git 에 안 올림)
// 기본: 키가 있는 것을 Claude → Gemini → Groq 순서로 쓰고, 앞이 실패하면 다음으로 넘긴다 (Claude 모델은 LLM_MODEL)
// LLM_PROVIDER=gemini|groq|claude|ollama 한 줄이면 그것 하나만 쓴다
// 공급사마다 Spring AI 의 ChatModel 을 키가 있을 때만 손으로 만든다 (자동 설정 starter 를 쓰지 않아 키 없이도 서버가 켜진다)
// 재시도는 공급사 SDK 가 아니라 다음 공급사로 넘기는 것으로 한다 (그래서 SDK 재시도는 0)
@Configuration
public class LlmConfig {

    static final String GEMINI_URL = "https://generativelanguage.googleapis.com";
    static final String GROQ_URL = "https://api.groq.com";

    @Bean
    LlmClient llmClient(Environment env) {
        List<LlmClient> chain = clients(env);
        LoggerFactory.getLogger(LlmConfig.class).info("LLM: {}", String.join(" → ", chain.stream().map(LlmClient::name).toList()));
        return chain.size() == 1 ? chain.get(0) : fallback(chain);
    }

    static List<LlmClient> clients(Environment env) {
        int timeout = env.getProperty("LLM_TIMEOUT_SECONDS", Integer.class, 30);
        String only = env.getProperty("LLM_PROVIDER", "").strip().toLowerCase(Locale.ROOT);
        String gemini = env.getProperty("GEMINI_API_KEY", ""), groq = env.getProperty("GROQ_API_KEY", "");
        String claude = env.getProperty("LLM_API_KEY", "");

        List<LlmClient> chain = new ArrayList<>();
        if (!claude.isBlank() && (only.isEmpty() || only.equals("claude"))) {
            chain.add(claude(claude, env.getProperty("LLM_MODEL", "claude-haiku-5-5"), timeout));
        }
        if (!gemini.isBlank() && (only.isEmpty() || only.equals("gemini"))) {
            chain.add(gemini(gemini, env.getProperty("GEMINI_MODEL", "gemini-3.1-flash-lite"), GEMINI_URL, timeout));
        }
        if (!groq.isBlank() && (only.isEmpty() || only.equals("groq"))) {
            chain.add(groq(groq, env.getProperty("GROQ_MODEL", "openai/gpt-oss-120b"), env.getProperty("GROQ_VISION_MODEL", "qwen/qwen3.8-27b"),
                    GROQ_URL, timeout));
        }
        // LLM_PROVIDER=ollama: 이 PC 의 로컬 모델(키 없음). 느리니 2분(OLLAMA_TIMEOUT_SECONDS)을 넘기면 포기
        if (only.equals("ollama")) {
            chain.add(openAiCompat("Ollama", "", env.getProperty("OLLAMA_MODEL", "qwen3.5:4b"), env.getProperty("OLLAMA_VISION_MODEL", "qwen3-vl:4b"),
                    env.getProperty("OLLAMA_URL", "http://localhost:11434/v1"), env.getProperty("OLLAMA_TIMEOUT_SECONDS", Integer.class, 120), true));
        }
        if (chain.isEmpty()) {
            chain.add(noKey());
        }
        return chain;
    }

    // Anthropic: 공식 Java SDK 를 쓰는 Spring AI AnthropicChatModel. 사진 · PDF 모두 읽는다
    static LlmClient claude(String key, String model, int timeoutSeconds) {
        return claude(key, model, timeoutSeconds, null);
    }

    // baseUrl: 시험용 가짜 서버 주소. null 이면 SDK 기본(api.anthropic.com)
    static LlmClient claude(String key, String model, int timeoutSeconds, String baseUrl) {
        AnthropicChatOptions.Builder o = AnthropicChatOptions.builder();
        if (baseUrl != null) {
            o.baseUrl(baseUrl);
        }
        ChatModel m = AnthropicChatModel.builder().options(o.apiKey(key.strip()).model(model).maxTokens(2000)
                .effort(OutputConfig.Effort.LOW).timeout(Duration.ofSeconds(timeoutSeconds)).maxRetries(0).build()).build();
        return new SpringAiLlmClient("Claude", m, m, true);
    }

    // Gemini: Spring AI 2.0.3 의 GoogleGenAiChatOptions 는 temperature 를 비우면 0.7 로 채워 보낸다 → Gemini 기본값 1.0 을 직접 적는다
    // Gemini: 키를 쉼표로 여러 개 넣으면 돌아가며 쓰고, 한 키가 한도(429)에 걸리면 다음 키로 다시 보낸다
    static LlmClient gemini(String keys, String model, String baseUrl, int timeoutSeconds) {
        List<LlmClient> perKey = Arrays.stream(keys.split(",")).map(String::strip).filter(k -> !k.isEmpty()).map(k -> {
            Client client = Client.builder().apiKey(k).httpOptions(HttpOptions.builder().baseUrl(baseUrl).timeout(timeoutSeconds * 1000)
                    .retryOptions(HttpRetryOptions.builder().attempts(1)).build()).build();
            ChatModel m = GoogleGenAiChatModel.builder().genAiClient(client)
                    .options(GoogleGenAiChatOptions.builder().model(model).temperature(1.0).includeThoughts(false).build()).build();
            return (LlmClient) new SpringAiLlmClient("Gemini", m, m, true);
        }).toList();
        if (perKey.isEmpty()) {
            return noKey();
        }
        AtomicInteger next = new AtomicInteger();
        return new Chain("Gemini") {
            @Override
            public String ask(String system, String prompt, Attachment file, List<Object> tools) {
                int first = Math.floorMod(next.getAndIncrement(), perKey.size());
                LlmException last = null;
                for (int i = 0; i < perKey.size(); i++) {
                    try {
                        return perKey.get((first + i) % perKey.size()).ask(system, prompt, file, tools);
                    } catch (LlmException e) {
                        last = e;
                        if (e.status() != 429) {
                            break; // 키 문제가 아니면 다음 키로 안 보낸다
                        }
                    }
                }
                throw last;
            }
        };
    }

    // Groq: OpenAI 호환. 글만 있으면 textModel, 사진이 있으면 visionModel. PDF 는 못 읽는다
    static LlmClient groq(String key, String textModel, String visionModel, String baseUrl, int timeoutSeconds) {
        String url = baseUrl.replaceAll("/+$", "") + "/openai/v1";
        return new SpringAiLlmClient("Groq", openAi(key, textModel, url, timeoutSeconds, false), openAi(key, visionModel, url, timeoutSeconds, false), false);
    }

    // OpenAI 호환 chat completions 공용(이 PC 의 Ollama 등). baseUrl 은 .../v1 까지. 사진은 visionModel, PDF 는 못 읽는다
    // local 이면 키 없이 보내고 생각 과정을 끄라고 알린다 (작은 모델이 생각에 시간을 다 쓰지 않게)
    static LlmClient openAiCompat(String name, String key, String textModel, String visionModel, String baseUrl, int timeoutSeconds, boolean local) {
        if (!local && key.isBlank()) {
            return noKey();
        }
        return new SpringAiLlmClient(name, openAi(key, textModel, baseUrl, timeoutSeconds, local), openAi(key, visionModel, baseUrl, timeoutSeconds, local),
                false, !local);
    }

    private static ChatModel openAi(String key, String model, String baseUrl, int timeoutSeconds, boolean local) {
        OpenAiChatOptions.Builder o = OpenAiChatOptions.builder().baseUrl(baseUrl.replaceAll("/+$", "")).apiKey(key.strip()).model(model)
                .timeout(Duration.ofSeconds(timeoutSeconds)).maxRetries(0);
        if (local) {
            o.reasoningEffort("none");
        }
        return OpenAiChatModel.builder().options(o.build()).build();
    }

    static LlmClient noKey() {
        return new Chain("none") {
            @Override
            public String ask(String system, String prompt, Attachment file, List<Object> tools) {
                throw new LlmException("LLM 키가 설정되지 않았어요.");
            }
        };
    }

    // 앞에서부터 묻고, 실패(키 한도 · 오류 · 시간 초과)하면 다음 것에 묻는다. 다 실패하면 마지막 오류
    static LlmClient fallback(List<LlmClient> chain) {
        return new Chain(String.join(" → ", chain.stream().map(LlmClient::name).toList())) {
            @Override
            public String ask(String system, String prompt, Attachment file, List<Object> tools) {
                LlmException last = null;
                for (LlmClient c : chain) {
                    try {
                        return c.ask(system, prompt, file, tools);
                    } catch (ToolLoopLimitException e) {
                        throw e; // 공급사 장애가 아님: 다음 공급사도 같은 반복을 되풀이할 뿐이다
                    } catch (LlmException e) {
                        last = e;
                    }
                }
                throw last;
            }
        };
    }

    // 도구를 받는 ask 하나만 구현하면 되는 LlmClient
    private abstract static class Chain implements LlmClient {

        private final String name;

        Chain(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String ask(String system, String prompt, Attachment file) {
            return ask(system, prompt, file, List.of());
        }

        @Override
        public abstract String ask(String system, String prompt, Attachment file, List<Object> tools);
    }
}
