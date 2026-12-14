package com.g2rain.gateway;


import com.g2rain.gateway.client.BasisServiceClient;
import com.g2rain.gateway.client.InfraServiceClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.web.service.registry.HttpServiceGroup;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * <p>{@code Application} 是 Spring Boot 启动类，用于启动整个应用程序。</p>
 *
 * <p><b>主要功能：</b></p>
 * <ul>
 *     <li>自动启动 Spring Boot 应用上下文</li>
 *     <li>加载并初始化所有配置和组件</li>
 * </ul>
 *
 * <p><b>注解说明：</b></p>
 * <ul>
 *     <li>{@link EnableDiscoveryClient}：启用服务发现客户端，允许应用注册到 Nacos 等服务注册中心，并支持服务发现功能。</li>
 *     <li>{@link SpringBootApplication}：组合注解，包含：
 *         <ul>
 *             <li>{@link org.springframework.boot.autoconfigure.SpringBootApplication}：开启自动配置</li>
 *             <li>{@link org.springframework.context.annotation.ComponentScan}：开启组件扫描</li>
 *             <li>{@link org.springframework.context.annotation.Configuration}：声明配置类</li>
 *         </ul>
 *     </li>
 * </ul>
 *
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * // 启动应用
 * Application.main(new String[]{});
 * }</pre>
 *
 * @author alpha
 * @since 2025/10/6
 */
@ImportHttpServices(group = "g2rain-basis", types = BasisServiceClient.class, clientType = HttpServiceGroup.ClientType.WEB_CLIENT)
@ImportHttpServices(group = "g2rain-infra", types = InfraServiceClient.class, clientType = HttpServiceGroup.ClientType.WEB_CLIENT)
@EnableDiscoveryClient
@SpringBootApplication
public class Application {

    /**
     * 应用入口方法，启动 Spring Boot 应用。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
