package com.yellowdolphin.wageback.law;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import com.yellowdolphin.wageback.calculation.BasisTable;
import com.yellowdolphin.wageback.common.Words;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 검색 평가. 합격선은 설계_1127.md 4절에 코드보다 먼저 적었다 (설계 회의 무죄 조건 1).
// - 자유 질문: 하위 일꾼이 검색 코드를 보지 않고 쓴 30문항(dev) + 방식을 정한 뒤 따로 받은 30문항(holdout).
//   상위 3개 안에 정답 조각 하나라도 → 0.80 이상, 그리고 고정표 기준값 이상
// - 계산 항목 11종의 이름으로 검색: 그 항목 고정표 조문이 상위 3개 안 → 0.90 이상
// 합격선은 AI 근거로 쓸 후보 방식(hybrid = embeddinggemma + 글자 해시 순위 합치기)에 건다. 질문 벡터는 Ollama 에서 미리 받아 둔 것(*.vectors.json)이라 키 · 서버 없이 돈다.
// 글자 해시(대체 방식)는 수치만 남기고, 고정표 기준값 이상인지만 본다. 결과는 build/reports/law-eval.json (틀린 질문까지)
class LawRetrievalEvalTest {

    static final int K = 3;
    static final double FREE_BAR = 0.80, ITEM_BAR = 0.90;
    static final JsonMapper JSON = JsonMapper.builder().build();

    record Question(String q, List<String> gold, String topic) {
    }

    // 기준값: 낱말 → 계산 항목 → 고정표 조문 (검색 없이 표만 쓰는 방식). 평가 질문을 보기 전에 적었다
    static final Map<String, String> TABLE_WORDS = new LinkedHashMap<>();

    static {
        TABLE_WORDS.put("주휴", "WEEKLY_HOLIDAY");
        TABLE_WORDS.put("퇴직금", "SEVERANCE");
        TABLE_WORDS.put("최저", "MIN_WAGE_SHORTFALL");
        TABLE_WORDS.put("해고|잘렸|잘린|짤렸|나가라", "DISMISSAL_NOTICE");
        TABLE_WORDS.put("연차|휴가", "ANNUAL_LEAVE");
        TABLE_WORDS.put("휴업|쉬라고", "SHUTDOWN_ALLOWANCE");
        TABLE_WORDS.put("이자|지연", "DELAY_INTEREST");
        TABLE_WORDS.put("야근|연장|초과|잔업", "OVERTIME");
        TABLE_WORDS.put("밤|야간|새벽", "NIGHT");
        TABLE_WORDS.put("휴일|주말|일요일|공휴일", "HOLIDAY");
        TABLE_WORDS.put("월급|임금|밀린|체불|안 줘|급여|알바비", "BASE_WAGE");
    }

    static LawLibrary lib;
    static Map<String, float[]> recorded = new HashMap<>();
    static LawSearch semantic, hashing;

    static void setUpQuietly() {
        try {
            if (lib == null) {
                setUp();
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @BeforeAll
    static void setUp() throws IOException {
        lib = new LawLibrary();
        for (String f : List.of("law-questions", "law-questions-holdout", "item-labels")) {
            if (new ClassPathResource("law/" + f + ".vectors.json").exists()) {
                try (InputStream in = new ClassPathResource("law/" + f + ".vectors.json").getInputStream()) {
                    JsonNode root = JSON.readTree(in);
                    List<String> qs = new ArrayList<>();
                    root.path("questions").forEach(n -> qs.add(n.asString()));
                    recorded.putAll(PrecomputedEmbeddingModel.Vectors.unpack(root.path("vectors").asString(), qs, root.path("dim").asInt()));
                }
            }
        }
        // 미리 받아 둔 질문 벡터만 쓴다. 없는 질문이 오면 시험이 깨지게 (조용히 해시로 넘어가지 않게)
        Function<String, float[]> fromFile = q -> {
            float[] v = recorded.get(q);
            if (v == null) {
                throw new AssertionError("미리 받은 질문 벡터가 없다: " + q);
            }
            return v;
        };
        semantic = new LawSearch(lib, fromFile);
        hashing = new LawSearch(lib);
    }

    static List<String> table(String q) {
        Set<String> ids = new LinkedHashSet<>();
        for (var e : TABLE_WORDS.entrySet()) {
            for (String w : e.getKey().split("\\|")) {
                if (q.contains(w)) {
                    BasisTable.of(e.getValue()).forEach(b -> lib.cite(b.law(), b.article()).ifPresent(a -> ids.add(a.id())));
                    break;
                }
            }
        }
        return ids.stream().limit(K).toList();
    }

    static List<Question> load(String name) throws IOException {
        try (InputStream in = new ClassPathResource("law/" + name + ".json").getInputStream()) {
            return JSON.readValue(in, new TypeReference<List<Question>>() {
            });
        }
    }

    // 적중률의 95% Wilson 구간 [아래, 위]. 30문항이면 한 문항이 0.033 이라 구간이 넓다
    static List<Double> wilson(int hit, int n) {
        double z = 1.96, p = hit / (double) n, d = 1 + z * z / n, c = p + z * z / (2 * n), w = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n));
        return List.of(Math.round((c - w) / d * 1000) / 1000.0, Math.round((c + w) / d * 1000) / 1000.0);
    }

    // 한 질문 묶음의 세 방식 적중률과 질문별 기록
    static Map<String, Object> run(List<Question> qs) {
        int sem = 0, hash = 0, tab = 0, semNoGloss = 0, hashNoGloss = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Question q : qs) {
            LawSearch.Result s = semantic.search(q.q(), K), h = hashing.search(q.q(), K);
            assertThat(s.method()).isEqualTo("hybrid");
            List<String> t = table(q.q());
            boolean sh = s.ids().stream().anyMatch(q.gold()::contains), hh = h.ids().stream().anyMatch(q.gold()::contains),
                    th = t.stream().anyMatch(q.gold()::contains);
            semNoGloss += semantic.search(q.q(), K, false).ids().stream().anyMatch(q.gold()::contains) ? 1 : 0;
            hashNoGloss += hashing.search(q.q(), K, false).ids().stream().anyMatch(q.gold()::contains) ? 1 : 0;
            sem += sh ? 1 : 0;
            hash += hh ? 1 : 0;
            tab += th ? 1 : 0;
            rows.add(Map.of("q", q.q(), "topic", q.topic(), "gold", q.gold(), "hybrid", s.ids(), "hybridHit", sh, "hashing", h.ids(),
                    "hashingHit", hh, "table", t, "tableHit", th));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("n", qs.size());
        r.put("hybrid", sem / (double) qs.size());
        r.put("hashing", hash / (double) qs.size());
        r.put("table", tab / (double) qs.size());
        // 쉬운 말 사전 없이 (사전 낱말과 질문이 겹쳐 생긴 몫을 따로 보기 위해). 합격 판정에는 쓰지 않는다
        r.put("hybridNoGlossary", semNoGloss / (double) qs.size());
        r.put("hashingNoGlossary", hashNoGloss / (double) qs.size());
        r.put("hybridWilson95", wilson(sem, qs.size()));
        r.put("rows", rows);
        return r;
    }

    @Test
    void 검색_적중률을_재고_합격선_판정을_코드_표시와_맞춘다() throws IOException {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("k", K);
        report.put("bars", Map.of("free", FREE_BAR, "item", ITEM_BAR));
        List<String> sets = new ArrayList<>(List.of("law-questions"));
        if (new ClassPathResource("law/law-questions-holdout.json").exists()) {
            sets.add("law-questions-holdout");
        }
        Map<String, Map<String, Object>> results = new LinkedHashMap<>();
        for (String set : sets) {
            List<Question> qs = load(set);
            assertThat(qs).hasSize(30);
            results.put(set, run(qs));
        }
        report.put("free", results);

        int itemSem = 0, itemHash = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (String code : BasisTable.codes()) {
            String label = Words.label(code, "ko", code);
            Set<String> gold = new LinkedHashSet<>();
            BasisTable.of(code).forEach(b -> lib.cite(b.law(), b.article()).ifPresent(a -> gold.add(a.id())));
            List<String> s = semantic.search(label, K).ids(), h = hashing.search(label, K).ids();
            boolean sh = s.stream().anyMatch(gold::contains), hh = h.stream().anyMatch(gold::contains);
            itemSem += sh ? 1 : 0;
            itemHash += hh ? 1 : 0;
            items.add(Map.of("code", code, "label", label, "gold", gold, "hybrid", s, "hybridHit", sh, "hashing", h, "hashingHit", hh));
        }
        double n = BasisTable.codes().size();
        report.put("items", Map.of("hybrid", itemSem / n, "hashing", itemHash / n, "rows", items));

        Path out = Path.of("build", "reports", "law-eval.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report), StandardCharsets.UTF_8);
        results.forEach((set, r) -> System.out.printf("LAW-EVAL %s hybrid=%.3f %s hashing=%.3f table=%.3f | noGlossary hybrid=%.3f hashing=%.3f%n", set,
                r.get("hybrid"), r.get("hybridWilson95"), r.get("hashing"), r.get("table"), r.get("hybridNoGlossary"), r.get("hashingNoGlossary")));
        System.out.printf("LAW-EVAL items hybrid=%.3f hashing=%.3f%n", itemSem / n, itemHash / n);

        // 합격선을 넘었는지는 숨기지 않고 코드의 표시(HYBRID_MEETS_BAR)와 맞춘다. 못 넘으면 검색은 AI 근거로 쓰이지 않는다
        boolean pass = itemSem / n >= ITEM_BAR;
        for (var e : results.entrySet()) {
            double sem = (double) e.getValue().get("hybrid"), hash = (double) e.getValue().get("hashing"), tab = (double) e.getValue().get("table");
            pass &= sem >= FREE_BAR && sem >= tab;
            assertThat(sem).as(e.getKey() + " hybrid ≥ 고정표 기준값").isGreaterThanOrEqualTo(tab);
            assertThat(hash).as(e.getKey() + " 글자 해시 ≥ 고정표 기준값").isGreaterThanOrEqualTo(tab);
        }
        System.out.println("LAW-EVAL meetsBar=" + pass);
        assertThat(LawSearch.HYBRID_MEETS_BAR).as("평가 결과와 코드 표시가 같아야 한다").isEqualTo(pass);
        assertThat(semantic.search("연장근로수당", 3).trusted()).isEqualTo(pass);
        assertThat(hashing.search("야근", 3).trusted()).isFalse();
    }
}
