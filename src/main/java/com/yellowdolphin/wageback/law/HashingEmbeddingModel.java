package com.yellowdolphin.wageback.law;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

// 키 · 네트워크 없이 도는 임베딩: 글자 2 · 3그램을 해시 칸(DIM)에 TF-IDF 로 넣고 길이 1로 맞춘 벡터.
// 뜻을 배운 모델이 아니라 글자 겹침을 재는 방식이다. 쉬운 말 ↔ 법률 말 차이는 Glossary 가 질문을 늘려 메운다.
// IDF 는 법령 조각 전체로 한 번 정한다 (생성자). 같은 글은 언제나 같은 벡터 → 시험이 흔들리지 않는다
public class HashingEmbeddingModel implements EmbeddingModel {

    static final int DIM = 8192;

    private final float[] idf = new float[DIM];

    public HashingEmbeddingModel(Collection<String> corpus) {
        int[] df = new int[DIM];
        for (String text : corpus) {
            grams(text).keySet().forEach(b -> df[b]++);
        }
        int n = Math.max(1, corpus.size());
        for (int i = 0; i < DIM; i++) {
            idf[i] = (float) Math.log((n + 1.0) / (df[i] + 1.0)) + 1f;
        }
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> out = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            out.add(new Embedding(vector(texts.get(i)), i));
        }
        return new EmbeddingResponse(out);
    }

    @Override
    public float[] embed(Document document) {
        return vector(document.getText());
    }

    @Override
    public int dimensions() {
        return DIM;
    }

    float[] vector(String text) {
        float[] v = new float[DIM];
        grams(text).forEach((b, tf) -> v[b] += (float) (1 + Math.log(tf)) * idf[b]);
        double norm = 0;
        for (float x : v) {
            norm += x * x;
        }
        if (norm > 0) {
            float s = (float) (1 / Math.sqrt(norm));
            for (int i = 0; i < DIM; i++) {
                v[i] *= s;
            }
        }
        return v;
    }

    // 낱말(띄어쓰기 단위) 안의 글자 2 · 3그램 → 해시 칸별 개수. 한글 · 영문 · 숫자만 남긴다
    static Map<Integer, Integer> grams(String text) {
        Map<Integer, Integer> counts = new HashMap<>();
        if (text == null) {
            return counts;
        }
        for (String word : text.replaceAll("[^\\p{IsHangul}A-Za-z0-9]+", " ").strip().split(" ")) {
            for (int n = 2; n <= 3; n++) {
                for (int i = 0; i + n <= word.length(); i++) {
                    counts.merge(bucket(word.substring(i, i + n)), 1, Integer::sum);
                }
            }
            if (word.length() == 1) {
                counts.merge(bucket(word), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static int bucket(String gram) {
        CRC32 crc = new CRC32();
        crc.update(gram.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % DIM);
    }
}
