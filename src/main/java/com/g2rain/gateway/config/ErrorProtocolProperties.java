package com.g2rain.gateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 错误输出协议配置：命中的路径按 OpenAI 兼容格式输出网关自身产生的错误。
 *
 * @author alpha
 * @since 2026/12/7
 */
@Data
@ConfigurationProperties(prefix = "gateway.error-protocol")
public class ErrorProtocolProperties {

    /**
     * 使用 OpenAI 兼容错误体的路径（Ant 风格，网关收到的原始路径）；缺省为模型网关的 OpenAI 接口。
     */
    private List<String> openAiPaths = new ArrayList<>(List.of("/model/v1/**"));

    /**
     * 使用 JSON-RPC 错误体的路径（Ant 风格，网关收到的原始路径）；缺省为 MCP 注册中心的 MCP 端点。
     * 必须精确到端点：同一前缀下的管理接口仍是 Result 格式。
     */
    private List<String> jsonRpcPaths = new ArrayList<>(List.of("/tools/mcp"));
}
