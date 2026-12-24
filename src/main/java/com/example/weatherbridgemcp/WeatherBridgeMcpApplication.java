package com.example.weatherbridgemcp;

import com.example.weatherbridgemcp.service.WeatherService;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * Weather Bridge MCP — entry point.
 *
 * <p>Registers the two MCP tools ({@code getCurrentWeather}, {@code getForecast}) by
 * wrapping the {@link WeatherService} in a {@link ToolCallbackProvider}.  The
 * {@code spring-ai-starter-mcp-server-webmvc} auto-configuration then picks up the
 * provider and exposes the tools over the SSE endpoint at {@code /sse}.
 */
@SpringBootApplication
public class WeatherBridgeMcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(WeatherBridgeMcpApplication.class, args);
    }

    /**
     * HTTP client for OpenWeatherMap. Both timeouts are set so a slow or
     * unreachable upstream cannot hold a tool call open without limit.
     */
    @Bean
    public RestTemplate restTemplate(
            RestTemplateBuilder builder,
            @Value("${openweathermap.connect-timeout:2s}") Duration connectTimeout,
            @Value("${openweathermap.read-timeout:5s}") Duration readTimeout) {
        return builder
                .connectTimeout(connectTimeout)
                .readTimeout(readTimeout)
                .build();
    }

    @Bean
    public ToolCallbackProvider weatherTools(WeatherService weatherService) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(weatherService)
                .build();
    }
}
