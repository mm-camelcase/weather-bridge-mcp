package com.example.weatherbridgemcp.service;

import com.example.weatherbridgemcp.WeatherBridgeMcpApplication;
import com.example.weatherbridgemcp.audit.ToolAuditLog;
import com.example.weatherbridgemcp.exception.WeatherServiceException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Checks what an MCP client sees of the tools: names, descriptions, the JSON schema
 * of the parameters and the form of the result. Uses the same provider bean method
 * as the application.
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
                .contains("first\ndate that still has forecast slots")
                .contains("partial day")
                .doesNotContain("Day 1 is today");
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
        assertThat(forecast.at("/properties/days/description").asText()).contains("from 1 to 5", "first date that still has forecast slots");
        assertThat(requiredNames(forecast)).containsExactlyInAnyOrder("city", "days");
    }

    @Test
    void toolResultIsPlainTextNotAJsonEncodedString() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        upstream.expect(requestTo("https://example.invalid/weather?q=London&appid=unused&units=metric"))
                .andRespond(withSuccess("""
                        {"name": "London", "sys": {"country": "GB"}, "weather": [{"description": "mist"}],
                         "main": {"temp": 15.0, "feels_like": 13.5, "temp_min": 12.0, "temp_max": 17.0,
                                  "humidity": 80, "pressure": 1012}}
                        """, MediaType.APPLICATION_JSON));
        WeatherService service = new WeatherService(
                restTemplate, "unused", "https://example.invalid", new ToolAuditLog("unused"));

        String result = toolCallbacks(service).get("getCurrentWeather").call("{\"city\": \"London\"}");

        // The default converter would return "\"Current weather in London, GB:\\n  Conditions: ..." here.
        assertThat(result).startsWith("Current weather in London, GB:\n  Conditions:   Mist\n");
        assertThat(result).doesNotContain("\\n").doesNotContain("\"");
    }

    @Test
    void missingOrNullDays_isAClearValidationErrorWithoutAnUpstreamCall() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        ToolCallback forecast = toolCallbacks(
                new WeatherService(restTemplate, "unused", "https://example.invalid",
                        new ToolAuditLog("unused"))).get("getForecast");

        for (String arguments : List.of("{\"city\": \"Berlin\"}", "{\"city\": \"Berlin\", \"days\": null}")) {
            assertThatThrownBy(() -> forecast.call(arguments))
                    .hasMessage("Forecast days is required and must be between 1 and 5.")
                    .hasCauseInstanceOf(WeatherServiceException.class);
        }
        upstream.verify(); // no request was made
    }

    @Test
    void daysThatIsNotAWholeNumber_failsWithoutAnUpstreamCall() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        ToolCallback forecast = toolCallbacks(
                new WeatherService(restTemplate, "unused", "https://example.invalid",
                        new ToolAuditLog("unused"))).get("getForecast");

        // Spring AI converts the argument before the tool method runs, so the message is Java's own.
        assertThatThrownBy(() -> forecast.call("{\"city\": \"Berlin\", \"days\": 2.7}"))
                .hasMessageContaining("Rounding necessary");
        for (String days : List.of("99999999999", "\"abc\"")) {
            assertThatThrownBy(() -> forecast.call("{\"city\": \"Berlin\", \"days\": " + days + "}"))
                    .isInstanceOf(RuntimeException.class);
        }
        upstream.verify(); // no request was made
    }

    private Map<String, ToolDefinition> toolDefinitions() {
        WeatherService service = new WeatherService(
                new RestTemplate(), "unused", "https://example.invalid", new ToolAuditLog("unused"));
        Map<String, ToolDefinition> byName = new HashMap<>();
        toolCallbacks(service).forEach((name, callback) -> byName.put(name, callback.getToolDefinition()));
        return byName;
    }

    private Map<String, ToolCallback> toolCallbacks(WeatherService service) {
        Map<String, ToolCallback> byName = new HashMap<>();
        for (ToolCallback callback : new WeatherBridgeMcpApplication().weatherTools(service).getToolCallbacks()) {
            byName.put(callback.getToolDefinition().name(), callback);
        }
        return byName;
    }

    private List<String> requiredNames(JsonNode schema) {
        List<String> names = new ArrayList<>();
        schema.path("required").forEach(node -> names.add(node.asText()));
        return names;
    }
}
