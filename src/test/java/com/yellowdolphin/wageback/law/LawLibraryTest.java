package com.yellowdolphin.wageback.law;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.yellowdolphin.wageback.calculation.CalculationResult.Basis;
import com.yellowdolphin.wageback.calculation.BasisTable;

// 법령 조각 모음과 계산 엔진 고정표가 맞물리는지, 검색 · 임베딩의 기본 성질
class LawLibraryTest {

    static final LawLibrary LIB = new LawLibrary();

    @Test
    void 고정표의_모든_인용이_조각_원문에_있다() {
        assertThat(BasisTable.codes()).hasSize(11);
        for (String code : BasisTable.codes()) {
            for (Basis b : BasisTable.of(code)) {
                assertThat(LIB.cite(b.law(), b.article())).as(code + " " + b.law() + " " + b.article()).isPresent();
            }
        }
    }

    @Test
    void 조각마다_출처_시행일_받은날이_있고_법령은_네_개() {
        assertThat(LIB.all()).hasSizeGreaterThan(600);
        assertThat(LIB.all()).allSatisfy(a -> {
            assertThat(a.source()).startsWith("https://www.law.go.kr/");
            assertThat(a.effective()).matches("\\d{4}-\\d{2}-\\d{2}");
            assertThat(a.fetched()).matches("\\d{4}-\\d{2}-\\d{2}");
            assertThat(a.text()).isNotBlank();
        });
        assertThat(LIB.all().stream().map(LawLibrary.LawArticle::law).distinct())
                .containsExactlyInAnyOrder("근로기준법", "근로기준법 시행령", "근로자퇴직급여 보장법", "최저임금법");
    }

    @Test
    void 항_없는_인용은_제1항으로_찾고_첫_문장만_보여준다() {
        var a = LIB.cite("근로기준법", "제43조").orElseThrow();
        assertThat(a.id()).isEqualTo("근로기준법 제43조 제1항");
        assertThat(a.firstSentence()).isEqualTo("임금은 통화(通貨)로 직접 근로자에게 그 전액을 지급하여야 한다.");
        assertThat(LIB.cite("근로기준법", "제999조")).isEmpty();
    }

    @Test
    void 임베딩은_같은_글에_같은_벡터_길이는_1() {
        var m = new HashingEmbeddingModel(List.of("연장근로 가산", "퇴직금 평균임금"));
        float[] a = m.embed("연장근로"), b = m.embed("연장근로");
        assertThat(a).containsExactly(b);
        double norm = 0;
        for (float x : a) {
            norm += x * x;
        }
        assertThat(norm).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
        assertThat(m.embed("")).containsOnly(0f);
    }

    @Test
    void 검색은_점수_순으로_최대_5개_빈_질문은_빈_목록() {
        LawSearch s = new LawSearch(LIB);
        var r = s.search("야근수당은 얼마나 더 받아요?", 10);
        var hits = r.hits();
        assertThat(r.trusted()).isFalse(); // 해시는 합격선 밖 → AI 보조 맥락에 안 씀
        assertThat(r.method()).isEqualTo("hashing");
        assertThat(hits).hasSize(5);
        assertThat(hits.get(0).score()).isGreaterThanOrEqualTo(hits.get(4).score());
        assertThat(hits.stream().map(h -> h.article().id())).contains("근로기준법 제56조 제1항");
        assertThat(s.search(" ", 3).hits()).isEmpty();
    }
}
