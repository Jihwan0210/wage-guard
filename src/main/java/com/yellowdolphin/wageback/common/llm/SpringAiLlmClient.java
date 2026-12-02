package com.yellowdolphin.wageback.common.llm;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.MimeType;

// 공급사 하나를 Spring AI ChatClient 로 부른다. 공급사 차이(Anthropic · Gemini · OpenAI 호환)는 ChatModel 이 맡는다
// visionModel: 사진이 있을 때 쓸 모델(글 모델과 같으면 같은 것). readsPdf: PDF 를 보낼 수 있는지
// 실패는 모두 LlmException 으로 바꾼다. 공급사 HTTP 상태(429 등)는 status 에 남겨 Gemini 키 바꾸기가 쓴다
public class SpringAiLlmClient implements LlmClient {

    // 도구를 줄 때 한 번의 묻기에서 모델을 부르는 최대 횟수 · 시간. Spring AI 의 도구 반복(ToolCallingAdvisor)에는 상한 설정이 없고,
    // 도구가 「한도 넘음」을 돌려줘도 모델이 계속 부르면 끝나지 않는다. 그래서 모델 호출 자체를 세어 끊는다
    // (도구 4번 + 마지막 답 1번 = 5. 한 왕복에 도구를 여럿 부르면 왕복은 더 적다)
    public static final int MAX_MODEL_ROUNDS = 5;
    static final long MAX_TOOL_LOOP_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(60);

    private final String name;
    private final ChatModel textModel, visionModel;
    private final boolean readsPdf;
    private final boolean usesTools;

    public SpringAiLlmClient(String name, ChatModel textModel, ChatModel visionModel, boolean readsPdf) {
        this(name, textModel, visionModel, readsPdf, true);
    }

    // usesTools=false: 도구를 넘겨도 쓰지 않는다. 이 PC 의 작은 모델(Ollama qwen3.5:4b)은 도구를 주면 조문을 여러 번 읽고 조문 속 숫자를 옮겨 써
    // 숫자 검사에 걸려 고정 문장으로 끝나거나 시간을 넘겼다 (12-02 잼: 도구 없이 58초 · AI 문장, 도구 주면 102~166초 · 고정 문장 또는 503)
    public SpringAiLlmClient(String name, ChatModel textModel, ChatModel visionModel, boolean readsPdf, boolean usesTools) {
        this.name = name;
        this.textModel = textModel;
        this.visionModel = visionModel;
        this.readsPdf = readsPdf;
        this.usesTools = usesTools;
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
    public String ask(String system, String prompt, Attachment file, List<Object> tools) {
        if (file != null && !file.mediaType().startsWith("image/") && !readsPdf) {
            throw new LlmException(name + " 는 PDF 를 읽지 못해요.");
        }
        ChatModel model = file == null ? textModel : visionModel;
        boolean withTools = usesTools && !tools.isEmpty();
        if (withTools) {
            model = new Bounded(model);
        }
        try {
            ChatClient.ChatClientRequestSpec spec = ChatClient.create(model).prompt().system(system).user(u -> {
                u.text(prompt);
                if (file != null) {
                    u.media(MimeType.valueOf(file.mediaType()), new ByteArrayResource(file.data()));
                }
            });
            if (withTools) {
                spec = spec.tools(tools.toArray());
            }
            // 답 조각(Generation)을 모두 잇는다. Gemini 는 조각마다 Generation 을 만들고 생각 조각에 isThought 를 붙인다 → 뺀다
            ChatResponse response = spec.call().chatResponse();
            String text = response == null ? "" : response.getResults().stream().map(Generation::getOutput)
                    .filter(m -> !Boolean.TRUE.equals(m.getMetadata().get(GoogleGenAiChatModel.THOUGHT_METADATA_KEY)))
                    .map(m -> m.getText() == null ? "" : m.getText()).collect(Collectors.joining());
            // 생각 과정을 답 안에 섞어 주는 모델이 있다 (로컬 qwen 등)
            return text.replaceAll("(?s)<think>.*?</think>", "").strip();
        } catch (LlmException e) {
            throw e;
        } catch (RuntimeException e) {
            int status = status(e);
            throw new LlmException(status > 0 ? "LLM 응답 오류 " + status : "LLM 호출 실패: " + e.getClass().getSimpleName(), status, e);
        }
    }

    // 공급사 SDK 예외에서 HTTP 상태를 찾는다 (Spring AI 가 감싸도 원인 사슬을 따라간다)
    static int status(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof com.anthropic.errors.AnthropicServiceException a) {
                return a.statusCode();
            }
            if (t instanceof com.openai.errors.OpenAIServiceException o) {
                return o.statusCode();
            }
            if (t instanceof com.google.genai.errors.ApiException g) {
                return g.code();
            }
        }
        return 0;
    }

    // 모델 호출을 세는 감싸개. 상한을 넘거나 시간이 지나면 다음 왕복을 보내지 않고 ToolLoopLimitException
    static final class Bounded implements ChatModel {

        private final ChatModel delegate;
        private final long deadline = System.nanoTime() + MAX_TOOL_LOOP_NANOS;
        private int rounds;

        Bounded(ChatModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public synchronized ChatResponse call(Prompt prompt) {
            if (++rounds > MAX_MODEL_ROUNDS || rounds > 1 && System.nanoTime() - deadline > 0) {
                throw new ToolLoopLimitException(MAX_MODEL_ROUNDS);
            }
            return delegate.call(prompt);
        }

        @Override
        public ChatOptions getOptions() {
            return delegate.getOptions();
        }

        @Override
        @SuppressWarnings("removal")
        public ChatOptions getDefaultOptions() {
            return delegate.getDefaultOptions();
        }
    }
}
