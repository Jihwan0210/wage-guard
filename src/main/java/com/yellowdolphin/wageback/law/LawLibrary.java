package com.yellowdolphin.wageback.law;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// 법령 조각 모음 (resources/law/articles.json). 국가법령정보센터 현행 법령 원문을 조 · 항 단위로 자른 것
// 법령은 저작권법 제7조 제1호에 따라 보호받지 않는 저작물이라 그대로 싣는다. 조각마다 출처 주소 · 시행일 · 받은 날이 있다
@Component
public class LawLibrary {

    private final Map<String, LawArticle> byId = new LinkedHashMap<>();

    public LawLibrary() {
        this(new ClassPathResource("law/articles.json"));
    }

    LawLibrary(ClassPathResource file) {
        try (InputStream in = file.getInputStream()) {
            List<LawArticle> all = JsonMapper.builder().build().readValue(in, new TypeReference<List<LawArticle>>() {
            });
            all.forEach(a -> byId.put(a.id(), a));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<LawArticle> all() {
        return List.copyOf(byId.values());
    }

    public Optional<LawArticle> get(String id) {
        return Optional.ofNullable(id == null ? null : byId.get(id.strip()));
    }

    // 계산 엔진 고정표의 인용("근로기준법", "제56조 제1항" · "제43조")을 조각으로. 항이 없는 인용이 항으로 나뉜 조를 가리키면 제1항
    public Optional<LawArticle> cite(String law, String article) {
        String id = law + " " + article.strip();
        return get(id).or(() -> get(id + " 제1항"));
    }

    public record LawArticle(String id, String law, String article, int paragraph, String title, String text, String source,
            String effective, String fetched) {

        // 화면 한 줄용: 앞의 항 번호(①)와 끝의 꼬리표를 빼고 첫 문장만
        public String firstSentence() {
            String t = text.replaceFirst("^[①-⑳]\\s*", "");
            int end = t.indexOf("다. ");
            return end < 0 ? t : t.substring(0, end + 2);
        }
    }
}
