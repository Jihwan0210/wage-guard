package com.yellowdolphin.wageback.common.llm;

// 모델이 도구만 계속 불러 한 번의 묻기에서 모델 왕복 상한을 넘었다. 공급사 장애가 아니라서 다음 공급사로 넘기지 않는다
public class ToolLoopLimitException extends LlmException {

    public ToolLoopLimitException(int rounds) {
        super("도구 반복 한도(모델 왕복 " + rounds + "번)를 넘었어요.");
    }
}
