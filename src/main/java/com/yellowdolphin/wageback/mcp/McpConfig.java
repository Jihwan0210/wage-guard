package com.yellowdolphin.wageback.mcp;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.yellowdolphin.wageback.calculation.CalculationController;
import com.yellowdolphin.wageback.law.LawLibrary;
import com.yellowdolphin.wageback.law.LawSearch;

// MCP 서버가 켜졌을 때만(WAGE_MCP=true) 도구를 등록한다. Spring AI MCP 서버 자동 설정이 ToolCallbackProvider 빈을 도구로 연다
@Configuration
@ConditionalOnProperty(name = "spring.ai.mcp.server.enabled", havingValue = "true")
public class McpConfig {

    @Bean
    ToolCallbackProvider wageTools(CalculationController calculations, LawSearch search, LawLibrary library) {
        return MethodToolCallbackProvider.builder().toolObjects(new WageMcpTools(calculations, search, library)).build();
    }
}
