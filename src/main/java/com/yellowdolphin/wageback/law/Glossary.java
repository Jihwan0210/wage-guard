package com.yellowdolphin.wageback.law;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

// 근로자가 쓰는 쉬운 말 → 법조문에 나오는 말. 검색 질문 뒤에 붙여 글자 겹침 임베딩이 법조문을 찾게 한다.
// 평가 질문을 보기 전에 적었다 (평가에 맞춰 늘리지 않는다. 늘리면 평가 질문과 겹치지 않는 낱말로)
final class Glossary {

    private static final Map<String, String> WORDS = new LinkedHashMap<>();

    static {
        put("야근|잔업|오버타임|더 일|초과근무|늦게까지", "연장근로 가산 통상임금");
        put("밤|새벽|야간", "야간근로 오후 10시 오전 6시");
        put("주말|일요일|공휴일|빨간날|쉬는 날|휴일에", "휴일근로");
        put("주휴", "유급휴일 주휴일 1주 소정근로일 개근");
        put("월급|급여|알바비|일당|시급|돈", "임금");
        put("밀린|못 받|안 줘|안 주|안 들어|늦게 줘|체불|떼먹", "임금 지급하지 아니한 지급");
        put("월급날|급여일|지급일", "매월 1회 이상 일정한 날짜 지급");
        put("그만두|퇴사|관두|그만 뒀|그만뒀", "퇴직");
        put("퇴직금", "퇴직급여 계속근로기간 1년 30일분 평균임금");
        put("잘렸|잘린|해고|나가라|짤렸", "해고 예고 30일 전");
        put("최저시급|최저임금", "최저임금액 최저임금의 효력");
        put("수습", "수습 사용 중 3개월");
        put("연차|휴가", "연차 유급휴가 80퍼센트 출근");
        put("가게 사정|손님이 없|쉬라고|휴업|문 닫", "휴업수당 사용자의 귀책사유 휴업 평균임금 100분의 70");
        put("이자|지연", "지연이자 이율");
        put("14일|정산|청산", "금품 청산 14일 이내");
        put("알바|아르바이트|파트타임|단시간|짧게", "단시간근로자 소정근로시간 15시간 미만");
        put("5명|다섯 명|작은 가게|소규모", "상시 5명 미만 사용자 사업 또는 사업장 적용 범위");
        put("명세서", "임금명세서 교부");
        put("계약서", "근로계약 서면 명시 교부 근로조건");
        put("쉬는 시간|휴게|점심시간", "휴게시간 4시간 30분 8시간 1시간");
        put("떼고|공제|뗐|깎", "임금 공제 전액 지급");
        put("사장|대표|회사", "사용자");
    }

    private static void put(String from, String to) {
        WORDS.put(from, to);
    }

    private Glossary() {
    }

    static String expand(String question) {
        Set<String> add = new LinkedHashSet<>();
        for (var e : WORDS.entrySet()) {
            for (String w : e.getKey().split("\\|")) {
                if (question.contains(w)) {
                    add.add(e.getValue());
                    break;
                }
            }
        }
        return add.isEmpty() ? question : question + " " + String.join(" ", add);
    }
}
