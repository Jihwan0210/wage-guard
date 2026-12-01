package com.yellowdolphin.wageback.law;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.core.io.ClassPathResource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 법령 조각 벡터는 미리 만들어 둔 것(resources/law/vectors-embeddinggemma.json, 이 PC 의 Ollama embeddinggemma:300m)을 쓰고,
// 질문만 그때그때 query 함수로 바꾼다. 서버가 켜질 때 677조각을 다시 임베딩하지 않아도 된다
public class PrecomputedEmbeddingModel implements EmbeddingModel {

    public static final String FILE = "law/vectors-embeddinggemma.json";

    private final Map<String, float[]> docs;
    private final Function<String, float[]> query;
    private final int dim;

    // docs: 조각 검색 글(LawSearch.content) → 벡터. query: 질문 → 벡터 (앞머리 붙이기는 query 쪽이 한다)
    PrecomputedEmbeddingModel(Map<String, float[]> docs, int dim, Function<String, float[]> query) {
        this.docs = docs;
        this.dim = dim;
        this.query = query;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> out = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            float[] v = docs.get(texts.get(i));
            out.add(new Embedding(v != null ? v : query.apply(texts.get(i)), i));
        }
        return new EmbeddingResponse(out);
    }

    @Override
    public float[] embed(Document document) {
        return call(new EmbeddingRequest(List.of(document.getText()), null)).getResult().getOutput();
    }

    @Override
    public int dimensions() {
        return dim;
    }

    // 미리 만든 벡터 파일: ids 순서대로 float32(little endian) 를 이어 붙여 base64
    public record Vectors(String model, int dim, String queryPrefix, Map<String, float[]> byId) {

        public static Vectors load() {
            try (InputStream in = new ClassPathResource(FILE).getInputStream()) {
                JsonNode root = JsonMapper.builder().build().readTree(in);
                int dim = root.path("dim").asInt();
                List<String> ids = new ArrayList<>();
                root.path("ids").forEach(n -> ids.add(n.asString()));
                return new Vectors(root.path("model").asString(), dim, root.path("queryPrefix").asString(), unpack(root.path("vectors").asString(), ids, dim));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public static Map<String, float[]> unpack(String base64, List<String> keys, int dim) {
            ByteBuffer buf = ByteBuffer.wrap(Base64.getDecoder().decode(base64)).order(ByteOrder.LITTLE_ENDIAN);
            if (buf.remaining() != keys.size() * dim * 4) {
                throw new IllegalStateException("벡터 수가 조각 수와 다르다");
            }
            Map<String, float[]> out = new HashMap<>();
            for (String k : keys) {
                float[] v = new float[dim];
                buf.asFloatBuffer().get(v);
                buf.position(buf.position() + dim * 4);
                out.put(k, v);
            }
            return out;
        }
    }
}
