package com.g2rain.gateway.exception;

import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.ErrorKind;
import com.g2rain.common.exception.ExceptionProcessor;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.model.Result;
import com.g2rain.gateway.config.ErrorProtocolProperties;
import com.g2rain.gateway.enums.GatewayErrorCode;
import com.g2rain.gateway.utils.Constants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("全局错误处理器测试")
public class GlobalErrorHandlerTest {

    private GlobalErrorHandler globalErrorHandler;

    @Mock
    private ExceptionProcessor exceptionProcessor;

    private Result<Void> localized;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        globalErrorHandler = new GlobalErrorHandler(exceptionProcessor, new ErrorProtocolProperties());
    }

    @Test
    @DisplayName("测试获取处理顺序")
    void testGetOrder() {
        assertEquals(Ordered.HIGHEST_PRECEDENCE, globalErrorHandler.getOrder());
    }

    @Test
    @DisplayName("测试处理业务异常")
    void testHandleBusinessException() {
        // 准备测试数据
        MockServerHttpRequest request = MockServerHttpRequest.get("/test").build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        exchange.getAttributes().put(Constants.ACCEPT_LANGUAGE_ATTRIBUTE, "zh-CN");

        BusinessException exception = new BusinessException(SystemErrorCode.PARAM_REQUIRED, "testParam");

        // 模拟异常处理器行为
        Result<Void> result = Result.error(SystemErrorCode.PARAM_REQUIRED.kind(), SystemErrorCode.PARAM_REQUIRED.code(), "参数不允许为空");
        when(exceptionProcessor.process(any(BusinessException.class), any())).thenReturn(result);

        // 执行处理
        Mono<Void> monoResult = globalErrorHandler.handle(exchange, exception);

        // 验证结果（由于是异步操作，这里主要验证不抛出异常）
        assertDoesNotThrow(() -> monoResult.block());

        // 验证响应设置
        assertEquals(HttpStatus.OK, exchange.getResponse().getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, exchange.getResponse().getHeaders().getContentType());

        // 验证方法调用
        verify(exceptionProcessor).process(any(BusinessException.class), any());
    }

    @Test
    @DisplayName("测试处理普通异常")
    void testHandleRegularException() {
        // 准备测试数据
        MockServerHttpRequest request = MockServerHttpRequest.get("/test").build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        exchange.getAttributes().put(Constants.ACCEPT_LANGUAGE_ATTRIBUTE, "zh-CN");

        Exception exception = new RuntimeException("普通异常");

        // 模拟异常处理器行为
        Result<Void> result = Result.error(ErrorKind.INTERNAL, "system.50001", "系统内部错误");
        when(exceptionProcessor.process(any(BusinessException.class), any())).thenReturn(result);

        // 执行处理
        Mono<Void> monoResult = globalErrorHandler.handle(exchange, exception);

        // 验证结果
        assertDoesNotThrow(() -> monoResult.block());

        // 验证响应设置
        assertEquals(HttpStatus.OK, exchange.getResponse().getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, exchange.getResponse().getHeaders().getContentType());
        
        // 验证方法调用
        verify(exceptionProcessor).process(any(BusinessException.class), any());
    }

    @Test
    @DisplayName("测试处理已提交的响应")
    void testHandleCommittedResponse() {
        // 准备测试数据
        MockServerHttpRequest request = MockServerHttpRequest.get("/test").build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        // 模拟已提交的响应
        exchange.getResponse().setStatusCode(HttpStatus.OK);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().setComplete().block();

        Exception exception = new RuntimeException("异常");

        // 执行处理
        Mono<Void> monoResult = globalErrorHandler.handle(exchange, exception);

        // 验证结果应该抛出异常，因为响应已提交
        assertThrows(RuntimeException.class, () -> monoResult.block());
    }

    @Test
    @DisplayName("命中路径的 API Key 无效按 OpenAI 格式返回 401")
    void rendersApiKeyInvalidAsOpenAi() {
        MockServerWebExchange exchange = exchange("/model/v1/chat/completions");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new BusinessException(GatewayErrorCode.API_KEY_INVALID)).block());

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"type\":\"authentication_error\""));
        assertTrue(body.contains("\"code\":\"gateway.40005\""));
    }

    @Test
    @DisplayName("未命中路径返回 200 与带类别的 Result")
    void keepsResultOffOpenAiPath() {
        MockServerWebExchange exchange = exchange("/admin/models");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new BusinessException(GatewayErrorCode.API_KEY_INVALID)).block());

        assertEquals(HttpStatus.OK, exchange.getResponse().getStatusCode());
        assertEquals(ErrorKind.UNAUTHENTICATED, localized.getErrorKind());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"errorCode\":\"gateway.40005\""));
    }

    @Test
    @DisplayName("命中路径的非业务异常返回 500 与 server_error")
    void rendersUnexpectedAsServerError() {
        MockServerWebExchange exchange = exchange("/model/v1/embeddings");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new IllegalStateException("boom")).block());

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, exchange.getResponse().getStatusCode());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"type\":\"server_error\""));
    }

    @Test
    @DisplayName("MCP 端点的 API Key 无效按 JSON-RPC 返回 401")
    void rendersApiKeyInvalidAsJsonRpc() {
        MockServerWebExchange exchange = exchange("/tools/mcp");
        exchange.getAttributes().put(Constants.REQ_BODY_ATTRIBUTE, "{\"id\":9}");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new BusinessException(GatewayErrorCode.API_KEY_INVALID)).block());

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"jsonrpc\":\"2.0\""));
        assertTrue(body.contains("\"code\":-32011"));
        assertTrue(body.contains("\"errorCode\":\"gateway.40005\""));
        assertTrue(body.contains("\"id\":9"));
    }

    @Test
    @DisplayName("MCP 端点没有请求体时 id 为 null")
    void jsonRpcIdNullWhenBodyMissing() {
        MockServerWebExchange exchange = exchange("/tools/mcp");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new BusinessException(GatewayErrorCode.API_KEY_INVALID)).block());

        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"id\":null"));
    }

    @Test
    @DisplayName("MCP 管理接口仍返回 Result")
    void keepsResultOnMcpAdminPath() {
        MockServerWebExchange exchange = exchange("/tools/mcp_tool_profile");
        localizeFromException();

        assertDoesNotThrow(() -> globalErrorHandler.handle(exchange, new BusinessException(GatewayErrorCode.API_KEY_INVALID)).block());

        assertEquals(HttpStatus.OK, exchange.getResponse().getStatusCode());
        assertEquals(ErrorKind.UNAUTHENTICATED, localized.getErrorKind());
        String body = exchange.getResponse().getBodyAsString().block();
        assertNotNull(body);
        assertTrue(body.contains("\"errorCode\":\"gateway.40005\""));
    }

    private void localizeFromException() {
        when(exceptionProcessor.process(any(BusinessException.class), any())).thenAnswer(invocation -> {
            BusinessException ex = invocation.getArgument(0);
            localized = Result.error(ex.getErrorKind(), ex.getErrorCode(), ex.getErrorMessage());
            return localized;
        });
    }

    private static MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
    }
}