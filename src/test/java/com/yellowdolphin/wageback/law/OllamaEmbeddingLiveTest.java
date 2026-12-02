package com.yellowdolphin.wageback.law;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.HttpURLConnection;
import java.net.URI;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

// 이 PC 에 Ollama 가 켜져 있을 때만 돈다 (없으면 건너뜀): 서버가 실제로 쓰는 질문 임베딩(OpenAI 호환 /v1/embeddings)이
// 평가에 쓴 미리 받은 질문 벡터(/api/embed)와 같은지, 조각 벡터 파일이 지금 모델과 같은지
class OllamaEmbeddingLiveTest {

    @BeforeAll
    static void needOllama() {
        boolean up;
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("http://localhost:11434/api/tags").toURL().openConnection();
            c.setConnectTimeout(500);
            up = c.getResponseCode() == 200;
        } catch (Exception e) {
            up = false;
        }
        assumeTrue(up, "Ollama 가 꺼져 있어 건너뜀");
        // 모델을 처음 올리는 데 5초(서버의 질문 임베딩 시간 제한)를 넘길 수 있다. 그때는 서버가 설계대로 해시로 대신하므로
        // 시험은 모델을 한 번 데운 뒤 잰다 (데우기는 시간 제한을 넉넉히)
        LawSearch.ollama(new MockEnvironment().withProperty("LAW_EMBEDDING_TIMEOUT_SECONDS", "120")).apply("데우기");
        LawRetrievalEvalTest.setUpQuietly();
    }

    static double cos(float[] a, float[] b) {
        double d = 0, x = 0, y = 0;
        for (int i = 0; i < a.length; i++) {
            d += a[i] * b[i];
            x += a[i] * a[i];
            y += b[i] * b[i];
        }
        return d / Math.sqrt(x * y);
    }

    @Test
    void 서버의_질문_임베딩이_평가에_쓴_벡터와_같다() {
        Function<String, float[]> live = LawSearch.ollama(new MockEnvironment());
        for (String q : LawRetrievalEvalTest.recorded.keySet().stream().sorted().limit(5).toList()) {
            assertThat(cos(live.apply(q), LawRetrievalEvalTest.recorded.get(q))).as(q).isGreaterThan(0.99);
        }
    }

    @Test
    void Ollama_로_켠_검색은_hybrid_로_찾는다() {
        LawSearch s = new LawSearch(new LawLibrary(), new MockEnvironment().withProperty("LAW_EMBEDDING", "ollama"));
        LawSearch.Result r = s.search("사장님이 내일부터 나오지 말래요", 3);
        assertThat(r.method()).isEqualTo("hybrid");
        assertThat(r.hits()).hasSize(3);
    }
}
