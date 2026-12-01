package com.yellowdolphin.wageback.explanation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.yellowdolphin.wageback.law.LawLibrary;

// 해설을 쓰는 AI 가 부를 수 있는 도구 (Spring AI tool calling). 요청 하나에 한 벌 만든다.
// 둘 다 읽기만 한다: 계산 결과 · 금액은 이 객체에 들어오지 않고(항목 키와 조문 id 만), 법령 모음은 바뀌지 않는다.
// 이번 계산의 고정표 조문만 읽게 한다 (검색 결과는 평가 합격선을 못 넘어 근거로 주지 않는다: LawSearch.HYBRID_MEETS_BAR)
public class ExplanationTools {

    static final int MAX_CALLS = 4; // Spring AI 의 도구 반복에는 상한이 없어 여기서 막는다

    private final LawLibrary library;
    private final Map<String, List<String>> basisByKey; // 항목 키 → 고정표 조문 id
    private final Set<String> allowed = new LinkedHashSet<>();
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    ExplanationTools(LawLibrary library, Map<String, List<String>> basisByKey) {
        this.library = library;
        this.basisByKey = Collections.unmodifiableMap(new LinkedHashMap<>(basisByKey));
        basisByKey.values().forEach(allowed::addAll);
    }

    @Tool(name = "getItemBasis", description = "계산 항목 키(예: OVERTIME, OVERTIME_2)의 근거 조문 id 와 조 제목 목록을 돌려준다. 금액은 돌려주지 않는다")
    public List<Map<String, String>> getItemBasis(@ToolParam(description = "항목 키") String key) {
        if (!count("getItemBasis(" + key + ")")) {
            return List.of(Map.of("error", "도구 호출 한도를 넘었어요. 지금까지 읽은 것으로 답하세요."));
        }
        List<Map<String, String>> out = new ArrayList<>();
        for (String id : basisByKey.getOrDefault(key == null ? "" : key.strip(), List.of())) {
            library.get(id).ifPresent(a -> out.add(Map.of("id", a.id(), "title", a.title())));
        }
        return out;
    }

    @Tool(name = "getArticle", description = "조문 id(예: 근로기준법 제56조 제1항)의 원문을 돌려준다. 이번 계산의 근거 조문만 읽을 수 있다")
    public Map<String, String> getArticle(@ToolParam(description = "조문 id") String id) {
        if (!count("getArticle(" + id + ")")) {
            return Map.of("error", "도구 호출 한도를 넘었어요. 지금까지 읽은 것으로 답하세요.");
        }
        if (id == null || !allowed.contains(id.strip())) {
            return Map.of("error", "이번 계산의 근거 조문이 아니에요.");
        }
        return library.get(id.strip()).map(a -> Map.of("id", a.id(), "title", a.title(), "text", a.text())).orElse(Map.of("error", "없는 조문이에요."));
    }

    private boolean count(String call) {
        synchronized (calls) {
            calls.add(call);
            return calls.size() <= MAX_CALLS;
        }
    }

    // 이번 요청에서 부른 도구 기록 (로그 · 시험용)
    List<String> calls() {
        return List.copyOf(calls);
    }
}
