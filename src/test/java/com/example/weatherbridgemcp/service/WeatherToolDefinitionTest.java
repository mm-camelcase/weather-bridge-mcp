package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.WeatherBridgeMcpApplication;
import com.example.weatherbridgemcp.audit.ToolAuditLog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the tool definitions an MCP client sees: names, descriptions and the
 * JSON schema of the parameters. Uses the same provider bean method as the application.
 */
class WeatherToolDefinitionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void bothToolsAreRegisteredWithADescription() {
        Map<String, ToolDefinition> tools = toolDefinitions();

        assertThat(tools).containsOnlyKeys("getCurrentWeather", "getForecast");
        assertThat(tools.get("getCurrentWeather").description()).contains("current weather");
        assertThat(tools.get("getForecast").description())
                .contains("minimum and maximum temperature")
                .contains("partial day");
    }

    @Test
    void everyParameterIsRequiredAndDescribed() throws Exception {
        Map<String, ToolDefinition> tools = toolDefinitions();

        JsonNode current = objectMapper.readTree(tools.get("getCurrentWeather").inputSchema());
        assertThat(current.at("/properties/city/type").asText()).isEqualTo("string");
        assertThat(current.at("/properties/city/description").asText()).contains("City name", "100 characters");
        assertThat(requiredNames(current)).containsExactly("city");

        JsonNode forecast = objectMapper.readTree(tools.get("getForecast").inputSchema());
        assertThat(forecast.at("/properties/city/description").asText()).contains("City name", "100 characters");
        assertThat(forecast.at("/properties/days/type").asText()).isEqualTo("integer");
        assertThat(forecast.at("/properties/days/description").asText()).contains("from 1 to 5");
        assertThat(requiredNames(forecast)).containsExactlyInAnyOrder("city", "days");
    }

    private Map<String, ToolDefinition> toolDefinitions() {
        WeatherService service = new WeatherService(
                new RestTemplate(), "unused", "https://example.invalid", new ToolAuditLog("unused"));
        Map<String, ToolDefinition> byName = new HashMap<>();
        for (ToolCallback callback : new WeatherBridgeMcpApplication().weatherTools(service).getToolCallbacks()) {
            byName.put(callback.getToolDefinition().name(), callback.getToolDefinition());
        }
        return byName;
    }

    private List<String> requiredNames(JsonNode schema) {
        List<String> names = new ArrayList<>();
        schema.path("required").forEach(node -> names.add(node.asText()));
        return names;
    }
}
