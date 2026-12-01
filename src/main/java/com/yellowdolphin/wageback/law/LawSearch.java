package com.yellowdolphin.wageback.law;

import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.stereotype.Component;

import com.yellowdolphin.wageback.law.LawLibrary.LawArticle;

// 법령 조각 검색(RAG 의 R). Spring AI SimpleVectorStore 에 서버가 켜질 때 조각 전부를 넣는다 (메모리, 새 DB 서버 없음).
// 임베딩은 키 없이 도는 HashingEmbeddingModel. 질문은 Glossary 로 법률 말을 붙여 찾는다
@Component
public class LawSearch {

    static final int MAX_K = 5;

    private final LawLibrary library;
    private final SimpleVectorStore store;

    public LawSearch(LawLibrary library) {
        this.library = library;
        List<LawArticle> all = library.all();
        HashingEmbeddingModel embedding = new HashingEmbeddingModel(all.stream().map(LawSearch::content).toList());
        store = SimpleVectorStore.builder(embedding).build();
        store.add(all.stream().map(a -> new Document(a.id(), content(a), Map.of("law", a.law(), "article", a.article()))).toList());
    }

    // 조각에서 검색에 쓰는 글: 법 이름 + 조 제목 + 본문
    static String content(LawArticle a) {
        return a.law() + " " + a.title() + " " + a.text();
    }

    // 점수 높은 순 k 개(최대 5). 빈 질문은 빈 목록
    public List<Hit> search(String question, int k) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String q = question.length() > 500 ? question.substring(0, 500) : question;
        List<Document> docs = store.similaritySearch(SearchRequest.builder().query(Glossary.expand(q)).topK(Math.max(1, Math.min(MAX_K, k)))
                .similarityThresholdAll().build());
        return docs.stream().map(d -> new Hit(library.get(d.getId()).orElseThrow(), d.getScore() == null ? 0 : d.getScore())).toList();
    }

    public record Hit(LawArticle article, double score) {
    }
}
