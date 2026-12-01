package com.yellowdolphin.wageback.calculation;

import java.util.List;
import java.util.Set;

import com.yellowdolphin.wageback.calculation.CalculationResult.Basis;

// 계산 엔진의 항목 코드 → 법 조문 고정표를 밖(해설 · 평가 · MCP)에서 읽는 창구. 읽기만 한다
public final class BasisTable {

    private BasisTable() {
    }

    public static Set<String> codes() {
        return RuleEngine.basisCodes();
    }

    // 모르는 코드면 빈 목록
    public static List<Basis> of(String code) {
        List<Basis> b = code == null ? null : RuleEngine.basisOf(code);
        return b == null ? List.of() : b;
    }
}
