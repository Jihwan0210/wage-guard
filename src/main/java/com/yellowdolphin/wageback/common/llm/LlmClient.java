package com.yellowdolphin.wageback.common.llm;

import java.util.List;

// LLM 호출. 시험에서는 가짜로 바꿔 끼운다
public interface LlmClient {

    // 답 글자를 돌려준다. 키 없음 · 실패 · 시간 초과는 LlmException
    String ask(String system, String prompt, Attachment file);

    // 모델이 부를 수 있는 도구(@Tool 메서드를 가진 객체)를 같이 넘긴다. 도구를 못 쓰는 곳(시험용 가짜 등)은 도구 없이 묻는다
    default String ask(String system, String prompt, Attachment file, List<Object> tools) {
        return ask(system, prompt, file);
    }

    // 로그 · 설정 확인용 이름
    default String name() {
        return getClass().getSimpleName();
    }

    // 같이 보낼 파일(이미지 · PDF). 없으면 null
    record Attachment(String mediaType, byte[] data) {
    }
}
