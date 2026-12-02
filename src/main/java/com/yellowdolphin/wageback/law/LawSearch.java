package com.yellowdolphin.wageback.law;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.env.Environment;

import com.yellowdolphin.wageback.law.LawLibrary.LawArticle;

// 법령 조각 검색(RAG 의 R). Spring AI SimpleVectorStore (메모리, 새 DB 서버 없음) 두 벌:
// 1) embeddinggemma: 조각 벡터는 미리 만든 파일, 질문 벡터는 이 PC 의 Ollama (LAW_EMBEDDING=ollama 일 때만). 글자 해시와 순위를 합쳐(hybrid) 쓴다
// 2) 글자 n-gram 해시(키 · 서버 없음): 기본값이자, Ollama 가 안 될 때 대신. 합격선에 못 미쳐 AI 근거로 쓰지 않는다(trusted=false)
// 빈은 MCP 가 켜졌을 때만 McpConfig 가 만든다
public class LawSearch {

    static final int MAX_K = 5, POOL = 20, RRF_K = 60;
    // 평가(LawRetrievalEvalTest)가 합격선을 넘었는지. 2026-12-02 기록 v2: dev 0.833, holdout 0.733 < 0.80 → false.
    // false 인 동안 검색 결과는 AI 해설의 근거로 넘기지 않는다 (설계 회의 무죄 조건 2). 평가 시험이 이 값과 실제 수치가 맞는지 확인한다
    static final boolean HYBRID_MEETS_BAR = false;
    private static final Logger LOG = LoggerFactory.getLogger(LawSearch.class);

    private final LawLibrary library;
    private final SimpleVectorStore hashing;
    private final SimpleVectorStore semantic; // null 이면 해시만

    public LawSearch(LawLibrary library, Environment env) {
        this(library, "ollama".equalsIgnoreCase(env.getProperty("LAW_EMBEDDING", "").strip()) ? ollama(env) : null);
    }

    // 키 없이 해시만 (시험용)
    public LawSearch(LawLibrary library) {
        this(library, (Function<String, float[]>) null);
    }

    // query: 질문 → embeddinggemma 벡터 (앞머리 붙이기 포함). null 이면 해시만
    LawSearch(LawLibrary library, Function<String, float[]> query) {
        this.library = library;
        List<LawArticle> all = library.all();
        List<Document> docs = all.stream().map(a -> new Document(a.id(), content(a), Map.of("law", a.law(), "article", a.article()))).toList();
        hashing = SimpleVectorStore.builder(new HashingEmbeddingModel(docs.stream().map(Document::getText).toList())).build();
        hashing.add(docs);
        if (query == null) {
            semantic = null;
        } else {
            PrecomputedEmbeddingModel.Vectors v = PrecomputedEmbeddingModel.Vectors.load();
            Map<String, float[]> byText = new HashMap<>();
            all.forEach(a -> byText.put(content(a), v.byId().get(a.id())));
            if (byText.containsValue(null)) {
                throw new IllegalStateException("미리 만든 벡터에 없는 조각이 있다: articles.json 과 벡터 파일을 같이 다시 만들 것");
            }
            semantic = SimpleVectorStore.builder(new PrecomputedEmbeddingModel(byText, v.dim(), query)).build();
            semantic.add(docs);
        }
        LOG.info("법령 검색: {} 조각, {}", all.size(), semantic == null ? "글자 해시" : "embeddinggemma(Ollama) + 글자 해시 대체");
    }

    // 이 PC 의 Ollama 를 OpenAI 호환 /v1/embeddings 로 부른다 (spring-ai-openai 그대로). 5초 넘기면 해시로 대신
    static Function<String, float[]> ollama(Environment env) {
        PrecomputedEmbeddingModel.Vectors v = PrecomputedEmbeddingModel.Vectors.load();
        EmbeddingModel m = new OpenAiEmbeddingModel(OpenAiEmbeddingOptions.builder()
                .baseUrl(env.getProperty("OLLAMA_URL", "http://localhost:11434/v1").replaceAll("/+$", "")).apiKey("ollama").model(v.model())
                .timeout(Duration.ofSeconds(env.getProperty("LAW_EMBEDDING_TIMEOUT_SECONDS", Integer.class, 5))).maxRetries(0).build());
        return q -> m.embed(v.queryPrefix() + q);
    }

    // 조각에서 검색에 쓰는 글: 법 이름 + 조 제목 + 본문
    static String content(LawArticle a) {
        return a.law() + " " + a.title() + " " + a.text();
    }

    // 점수 높은 순 k 개(최대 5). 빈 질문은 빈 목록
    public Result search(String question, int k) {
        return search(question, k, true);
    }

    // glossary=false: 쉬운 말 사전(Glossary) 없이. 평가가 사전 효과를 따로 재는 데만 쓴다 (사전 낱말이 평가 질문과 겹친다는 검토 지적)
    Result search(String question, int k, boolean glossary) {
        if (question == null || question.isBlank()) {
            return new Result(List.of(), false, "none");
        }
        String q = question.length() > 500 ? question.substring(0, 500) : question;
        int top = Math.max(1, Math.min(MAX_K, k));
        if (semantic != null) {
            try {
                return new Result(fuse(semantic.similaritySearch(SearchRequest.builder().query(q).topK(POOL).similarityThresholdAll().build()),
                        hashing.similaritySearch(SearchRequest.builder().query(glossary ? Glossary.expand(q) : q).topK(POOL).similarityThresholdAll().build()), top),
                        HYBRID_MEETS_BAR, "hybrid");
            } catch (RuntimeException e) {
                LOG.warn("embeddinggemma 질문 임베딩 실패 → 글자 해시로 대신: {}", e.getClass().getSimpleName());
            }
        }
        return new Result(hits(hashing.similaritySearch(SearchRequest.builder().query(glossary ? Glossary.expand(q) : q).topK(top).similarityThresholdAll().build())),
                false, "hashing");
    }

    // 두 방식의 순위를 합친다 (Reciprocal Rank Fusion, 흔히 쓰는 상수 60 그대로). 점수 = 방식마다 1 / (60 + 순위)
    // 뜻이 비슷한 말은 embeddinggemma 가, 항목 이름 · 법률 낱말이 그대로 나오는 질문은 글자 해시가 잘 찾는다 (평가기록 v1)
    private List<Hit> fuse(List<Document> a, List<Document> b, int top) {
        Map<String, Double> score = new java.util.LinkedHashMap<>();
        for (List<Document> list : List.of(a, b)) {
            for (int i = 0; i < list.size(); i++) {
                score.merge(list.get(i).getId(), 1.0 / (RRF_K + i + 1), Double::sum);
            }
        }
        return score.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(top)
                .map(e -> new Hit(library.get(e.getKey()).orElseThrow(), e.getValue())).toList();
    }

    private List<Hit> hits(List<Document> docs) {
        return docs.stream().map(d -> new Hit(library.get(d.getId()).orElseThrow(), d.getScore() == null ? 0 : d.getScore())).toList();
    }

    // trusted: 평가 합격선을 넘은 방식으로 찾았는지. false 면 AI 해설의 근거로 주지 않는다 (도구 · MCP 는 method 와 함께 참고로만)
    public record Result(List<Hit> hits, boolean trusted, String method) {

        public List<String> ids() {
            return hits.stream().map(h -> h.article().id()).toList();
        }
    }

    public record Hit(LawArticle article, double score) {
    }
}
