package com.yellowdolphin.wageback.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.yellowdolphin.wageback.calculation.CalculationController;
import com.yellowdolphin.wageback.calculation.CalculationRequest;
import com.yellowdolphin.wageback.calculation.InvalidCalculationException;
import com.yellowdolphin.wageback.law.LawLibrary;
import com.yellowdolphin.wageback.law.LawSearch;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// MCP 로 여는 도구 세 개. 화면이 쓰는 것과 같은 계산 엔진 · 법령 모음을 그대로 부른다 (MCP 용 계산을 따로 만들지 않는다)
public class WageMcpTools {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CalculationController calculations;
    private final LawSearch search;
    private final LawLibrary library;

    public WageMcpTools(CalculationController calculations, LawSearch search, LawLibrary library) {
        this.calculations = calculations;
        this.search = search;
        this.library = library;
    }

    // 요청은 JSON 글로 받는다: 계산 요청에는 빠져도 되는 칸이 많은데, Spring AI 가 record 로 만든 스키마는 모든 칸을 필수로 해서
    // 재직자(퇴사일 없음) 같은 흔한 입력이 막힌다. 칸 검사는 화면 API 와 같은 계산 엔진 검사(InvalidCalculationException)가 한다
    @Tool(name = "calculateUnpaidWages", description = """
            근로 조건으로 못 받은 임금 · 수당 · 퇴직금을 계산한다. 월급지킴이 화면과 같은 계산 엔진을 쓰고, 항목마다 금액 · 계산식 · 근거 조문을 돌려준다.
            금액은 이 결과만 쓰고 바꾸지 않는다. requestJson 은 POST /api/v1/calculations 본문과 같은 JSON 이다. 예:
            {"workplace":{"size":"FIVE_OR_MORE"},"employment":{"startDate":"2025-03-01","endDate":"2026-09-30"},
             "schedule":{"weeklyContractHours":40,"dailyContractHours":8,"workDaysPerWeek":5},
             "wage":{"type":"MONTHLY","baseAmount":2156880},
             "months":[{"month":"2026-09","paidAmount":0,"overtimeHours":10}]}
            size: UNDER_FIVE | FIVE_OR_MORE, wage.type: MONTHLY | HOURLY | DAILY. 재직 중이면 endDate 를 뺀다""")
    // 결과는 JSON 객체 그대로 돌려준다 (String 으로 돌려주면 한 번 더 JSON 글로 싸인다). 잘못된 입력은 예외 → MCP 결과에 isError=true
    public JsonNode calculateUnpaidWages(@ToolParam(description = "계산 요청 JSON 글") String requestJson) {
        CalculationRequest request;
        try {
            request = JSON.readValue(requestJson, CalculationRequest.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("requestJson 을 읽지 못했어요. 도구 설명의 예와 같은 모양인지 확인해 주세요.");
        }
        try {
            return JSON.readTree(calculations.create(request));
        } catch (InvalidCalculationException e) {
            throw new IllegalArgumentException((e.getMessage() == null ? "입력이 맞지 않아요." : e.getMessage()) + " 입력을 확인해 주세요.");
        } catch (RuntimeException e) {
            // 꼭 있어야 할 칸(workplace · employment · schedule · wage)이 빠진 경우 등. 내부 오류 글은 내보내지 않는다
            throw new IllegalArgumentException("계산하지 못했어요. workplace · employment · schedule · wage 칸이 모두 있는지 확인해 주세요.");
        }
    }

    @Tool(name = "searchLaw", description = """
            근로기준법 · 시행령 · 최저임금법 · 근로자퇴직급여 보장법 조문을 쉬운 말 질문으로 찾는다 (국가법령정보센터 현행 원문).
            trusted=false 면 평가 합격선(상위 3개 적중 0.80)에 못 미친 검색이라 참고로만 쓰고, 근거로 인용하기 전에 getArticle 로 원문을 확인한다""")
    public Map<String, Object> searchLaw(@ToolParam(description = "질문 (예: 야근수당은 얼마나 더 받나요)") String query,
            @ToolParam(description = "돌려받을 조문 수 1~5", required = false) Integer k) {
        LawSearch.Result r = search.search(query, k == null ? 3 : k);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("method", r.method());
        out.put("trusted", r.trusted());
        out.put("hits", r.hits().stream().map(h -> Map.of("id", h.article().id(), "title", h.article().title(), "text", h.article().text(),
                "score", Math.round(h.score() * 1000) / 1000.0, "source", h.article().source())).toList());
        return out;
    }

    @Tool(name = "getArticle", description = "조문 id(예: 근로기준법 제56조 제1항, 최저임금법 제6조 제1항)의 원문 · 조 제목 · 출처 주소 · 시행일을 돌려준다")
    public Map<String, Object> getArticle(@ToolParam(description = "조문 id") String id) {
        return library.get(id).<Map<String, Object>>map(a -> Map.of("id", a.id(), "law", a.law(), "title", a.title(), "text", a.text(), "source",
                a.source(), "effective", a.effective())).orElseThrow(() -> new IllegalArgumentException(
                        "없는 조문 id 예요. 예: 근로기준법 제56조 제1항, 근로자퇴직급여 보장법 제8조 제1항"));
    }
}
