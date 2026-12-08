package com.g2rain.gateway.exception;


import com.g2rain.common.exception.BaseError;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.ExceptionProcessor;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.exception.protocol.JsonRpcErrorBody;
import com.g2rain.common.exception.protocol.OpenAiErrorBody;
import com.g2rain.common.json.FailIgnoreFieldMixIn;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecBuilder;
import com.g2rain.common.model.Result;
import com.g2rain.gateway.config.ErrorProtocolProperties;
import com.g2rain.gateway.utils.Constants;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * <p>{@code GlobalErrorHandler} 是全局异常处理器，用于统一处理 WebFlux 环境下的异常，
 * 并将异常信息以 JSON 格式返回给客户端。</p>
 * <p>
 * 它实现了 {@link ErrorWebExceptionHandler} 接口，可拦截所有未被捕获的异常，
 * 并通过 {@link ExceptionProcessor} 转换为标准化的 {@link Result} 响应。
 * </p>
 *
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * @Bean
 * public GlobalErrorHandler globalErrorHandler(ExceptionProcessor exceptionProcessor,
 *                                              ErrorProtocolProperties properties) {
 *     return new GlobalErrorHandler(exceptionProcessor, properties);
 * }
 * }</pre>
 * <p>
 * 功能说明：
 * <ul>
 *     <li>拦截全局未处理异常</li>
 *     <li>将业务异常 {@link BusinessException} 转换为 {@link Result} JSON 响应</li>
 *     <li>日志记录异常信息</li>
 *     <li>命中 OpenAI 路径时按类别状态码返回 OpenAI 错误体；其余路径 HTTP 状态码为 {@code 200}，体为 {@link Result}</li>
 * </ul>
 * <p>
 * 示例日志：
 * <pre>{@code
 * log.error("全局异常处理: {}", ex.getMessage(), ex);
 * }</pre>
 *
 * @author alpha
 * @since 2025/9/26
 */
@Slf4j
public class GlobalErrorHandler implements ErrorWebExceptionHandler, Ordered {
    /**
     * JSON 编码器，定制了对象的序列化规则
     */
    private final JsonCodec jsonSerializer = JsonCodecBuilder.builder()
        .withDefaults()
        .withConfig(jsonMapper -> {
            jsonMapper.addMixIn(Result.class, FailIgnoreFieldMixIn.class);
            jsonMapper.addMixIn(BaseError.class, FailIgnoreFieldMixIn.class);
        })
        .build();

    /**
     * 异常处理器，用于将异常转换为统一的结果
     */
    private final ExceptionProcessor exceptionProcessor;

    /**
     * OpenAI 路径匹配器，构造时建好。
     */
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 使用 JSON-RPC 错误体的路径。
     */
    private final List<String> jsonRpcPaths;

    /**
     * 使用 OpenAI 兼容错误体的路径。
     */
    private final List<String> openAiPaths;

    public GlobalErrorHandler(ExceptionProcessor exceptionProcessor, ErrorProtocolProperties properties) {
        this.exceptionProcessor = exceptionProcessor;
        this.jsonRpcPaths = List.copyOf(properties.getJsonRpcPaths());
        this.openAiPaths = List.copyOf(properties.getOpenAiPaths());
    }

    /**
     * 全局异常处理方法。
     *
     * @param exchange 当前的 WebExchange 上下文
     * @param ex       待处理的异常
     * @return 处理完成的 Mono<Void>
     */
    @Override
    public @NonNull Mono<@NonNull Void> handle(@NonNull ServerWebExchange exchange, @NonNull Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        log.error("全局异常处理-{}: {}", ex.getClass().getSimpleName(), ex.getMessage(), ex);

        // 响应已提交，无法处理
        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        String acceptLanguage = exchange.getAttribute(Constants.ACCEPT_LANGUAGE_ATTRIBUTE);
        BusinessException be;
        if (ex instanceof BusinessException businessException) {
            be = businessException;
        } else {
            be = new BusinessException(SystemErrorCode.SYSTEM_INTERNAL_ERROR, ex.getMessage());
        }
        Result<Void> localized = exceptionProcessor.process(be, acceptLanguage);
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        Object body;
        if (matches(jsonRpcPaths, path)) {
            response.setStatusCode(HttpStatusCode.valueOf(be.getErrorKind().httpStatus()));
            body = JsonRpcErrorBody.of(JsonRpcErrorBody.requestIdOf(cachedBody(exchange)), localized);
        } else if (matches(openAiPaths, path)) {
            response.setStatusCode(HttpStatusCode.valueOf(be.getErrorKind().httpStatus()));
            body = OpenAiErrorBody.of(localized);
        } else {
            response.setStatusCode(HttpStatus.OK);
            body = localized;
        }
        String json = jsonSerializer.obj2str(body);

        DataBuffer buffer = response.bufferFactory().wrap(
            json.getBytes(StandardCharsets.UTF_8)
        );
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 返回该异常处理器的优先级，值越大优先级越低。
     *
     * @return 优先级值
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    private static String cachedBody(ServerWebExchange exchange) {
        Object cached = exchange.getAttribute(Constants.REQ_BODY_ATTRIBUTE);
        if (cached instanceof String body) {
            return body;
        }
        return null;
    }

    private boolean matches(List<String> patterns, String path) {
        for (String pattern : patterns) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
}
