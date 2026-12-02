package com.yellowdolphin.wageback.mcp;

import java.util.Arrays;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import com.yellowdolphin.wageback.calculation.CalculationController;
import com.yellowdolphin.wageback.law.LawLibrary;
import com.yellowdolphin.wageback.law.LawSearch;

// MCP 서버가 켜졌을 때만(WAGE_MCP=true) 도구와 법령 검색을 만든다. Spring AI MCP 서버 자동 설정이 ToolCallbackProvider 빈을 도구로 연다
// 운영(prod) 설정에서 켜면 서버를 켜지 않는다: 운영은 앞단 프록시 뒤라 X-Forwarded-For 를 Spring 이 풀어 보낸 곳을 바꾸므로,
// 「이 PC 에서 온 요청만」 검사를 믿을 수 없다
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
public class McpConfig {

    static void refuseProd(Environment env) {
        if (Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            throw new IllegalStateException("운영(prod) 설정에서는 MCP 서버를 켤 수 없어요. 이 PC 에서만 WAGE_MCP=true 로 켜세요.");
        }
    }

    // 법령 검색(SimpleVectorStore 677 조각)은 MCP 만 쓴다. MCP 가 꺼진 운영 서버에서는 만들지 않는다
    @Bean
    LawSearch lawSearch(LawLibrary library, Environment env) {
        refuseProd(env);
        return new LawSearch(library, env);
    }

    @Bean
    ToolCallbackProvider wageTools(CalculationController calculations, LawSearch search, LawLibrary library, Environment env) {
        refuseProd(env);
        return MethodToolCallbackProvider.builder().toolObjects(new WageMcpTools(calculations, search, library)).build();
    }
}
