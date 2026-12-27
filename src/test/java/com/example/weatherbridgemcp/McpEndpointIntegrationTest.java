package com.example.weatherbridgemcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end test at the MCP level.
 *
 * <p>The application runs on a random port with a bearer token configured. The MCP Java SDK
 * client connects over HTTP+SSE, lists the tools and calls them. OpenWeatherMap is replaced
 * by a local HTTP server, so the test also sees the exact request the server sends upstream.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // The SDK client leaves its SSE stream open after close(), and a graceful shutdown
        // would wait 30 seconds for it at the end of the test run.
        properties = "server.shutdown=immediate")
@ExtendWith(OutputCaptureExtension.class)
class McpEndpointIntegrationTest {

    private static final String AUTH_TOKEN = "integration-test-token-4b7e19";
    private static final String API_KEY = "integration-test-api-key-a81d";

    /** Raw request lines (path and query) received by the fake OpenWeatherMap. */
    private static final List<String> UPSTREAM_REQUESTS = new CopyOnWriteArrayList<>();
    private static final HttpServer FAKE_OPENWEATHERMAP = startFakeOpenWeatherMap();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("openweathermap.base-url",
                () -> "http://127.0.0.1:" + FAKE_OPENWEATHERMAP.getAddress().getPort() + "/data/2.5");
        registry.add("openweathermap.api-key", () -> API_KEY);
        registry.add("weatherbridge.security.auth-token", () -> AUTH_TOKEN);
        registry.add("weatherbridge.security.rate-limit-per-minute", () -> "10000");
    }

    @BeforeEach
    void clearUpstreamRequests() {
        UPSTREAM_REQUESTS.clear();
    }

    @AfterAll
    static void stopFakeOpenWeatherMap() {
        FAKE_OPENWEATHERMAP.stop(0);
    }

    // ── MCP client: list and call tools ────────────────────────────────────────

    @Test
    void listTools_returnsBothToolsWithDescribedParameters() {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            Map<String, McpSchema.Tool> tools = client.listTools().tools().stream()
                    .collect(Collectors.toMap(McpSchema.Tool::name, tool -> tool));

            assertThat(tools).containsOnlyKeys("getCurrentWeather", "getForecast");

            McpSchema.Tool forecast = tools.get("getForecast");
            assertThat(forecast.description()).contains("minimum and maximum temperature");
            assertThat(forecast.inputSchema().required()).containsExactlyInAnyOrder("city", "days");
            assertThat(forecast.inputSchema().properties().get("city").toString()).contains("City name");
            assertThat(forecast.inputSchema().properties().get("days").toString()).contains("from 1 to 5");
        }
    }

    @Test
    void callTool_getCurrentWeather_callsUpstreamAndWritesAnAuditLine(CapturedOutput output) {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest("getCurrentWeather", Map.of("city", "London")));

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            // Plain text with real line breaks, not a JSON-encoded string.
            assertThat(text(result)).startsWith("Current weather in London, GB:\n  Conditions:   Overcast clouds\n");
            assertThat(text(result)).contains("Temperature:  15.0°C (feels like 13.5°C)\n");
        }

        assertThat(UPSTREAM_REQUESTS)
                .containsExactly("/data/2.5/weather?q=London&appid=" + API_KEY + "&units=metric");
        assertThat(output.getAll()).containsPattern(
                "tool_call tool=getCurrentWeather args=\\{city=\"London\"} outcome=ok duration_ms=\\d+");
        assertThat(output.getAll()).doesNotContain(API_KEY).doesNotContain(AUTH_TOKEN);
    }

    @Test
    void callTool_getForecast_reportsMinAndMaxAcrossTheSlotsOfEachDay() {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest("getForecast", Map.of("city", "Berlin", "days", 1)));

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(result)).startsWith(
                    "1-day forecast for Berlin, DE (dates in the city's local time, UTC+00:00):\n\n");
            assertThat(text(result)).contains("  2023-06-10:  min 8.0°C / max 21.0°C, Clear sky\n");
        }

        assertThat(UPSTREAM_REQUESTS)
                .containsExactly("/data/2.5/forecast?q=Berlin&appid=" + API_KEY + "&units=metric&cnt=8");
    }

    @Test
    void callTool_encodesTheCityOnTheWire() {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            client.callTool(new McpSchema.CallToolRequest(
                    "getCurrentWeather", Map.of("city", "Newcastle & Gateshead&units=imperial")));
        }

        assertThat(UPSTREAM_REQUESTS).containsExactly(
                "/data/2.5/weather?q=Newcastle%20%26%20Gateshead%26units%3Dimperial&appid=" + API_KEY + "&units=metric");
    }

    @Test
    void callTool_withInvalidInput_returnsAToolErrorAndMakesNoUpstreamCall(CapturedOutput output) {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            McpSchema.CallToolResult blankCity = client.callTool(
                    new McpSchema.CallToolRequest("getCurrentWeather", Map.of("city", "   ")));
            McpSchema.CallToolResult tooManyDays = client.callTool(
                    new McpSchema.CallToolRequest("getForecast", Map.of("city", "Berlin", "days", 9)));

            assertThat(blankCity.isError()).isTrue();
            assertThat(text(blankCity)).contains("City must not be blank");
            assertThat(tooManyDays.isError()).isTrue();
            assertThat(text(tooManyDays)).contains("between 1 and 5");
        }

        assertThat(UPSTREAM_REQUESTS).isEmpty();
        assertThat(output.getAll()).contains("tool_call tool=getCurrentWeather args={} outcome=client_error");
        assertThat(output.getAll()).contains("tool_call tool=getForecast args={city=\"Berlin\"} outcome=client_error");
    }

    @Test
    void callTool_withMissingArguments_returnsAClearErrorAndIsAudited(CapturedOutput output) {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            McpSchema.CallToolResult noDays = client.callTool(
                    new McpSchema.CallToolRequest("getForecast", Map.of("city", "Berlin")));
            McpSchema.CallToolResult noCity = client.callTool(
                    new McpSchema.CallToolRequest("getCurrentWeather", Map.of()));

            assertThat(noDays.isError()).isTrue();
            assertThat(text(noDays)).isEqualTo("Forecast days is required and must be between 1 and 5.");
            assertThat(noCity.isError()).isTrue();
            assertThat(text(noCity)).isEqualTo("City must not be blank.");
        }

        assertThat(UPSTREAM_REQUESTS).isEmpty();
        assertThat(output.getAll()).contains("tool_call tool=getForecast args={city=\"Berlin\"} outcome=client_error");
        assertThat(output.getAll()).contains("tool_call tool=getCurrentWeather args={} outcome=client_error");
    }

    /** The README says these calls leave no audit line. Update it if this changes. */
    @Test
    void callsThatNeverReachATool_returnAnErrorAndAreNotAudited(CapturedOutput output) throws Exception {
        try (McpSyncClient client = connect(AUTH_TOKEN)) {
            for (Object days : new Object[] {"abc", 2.7, 99999999999L}) {
                McpSchema.CallToolResult result = client.callTool(
                        new McpSchema.CallToolRequest("getForecast", Map.of("city", "Berlin", "days", days)));
                assertThat(result.isError()).as("days=" + days).isTrue();
            }
            assertThatThrownBy(() -> client.callTool(new McpSchema.CallToolRequest("noSuchTool", Map.of())))
                    .isInstanceOf(McpError.class);
        }
        assertThat(get("/weather/forecast/Berlin?days=abc", "Bearer " + AUTH_TOKEN).statusCode()).isEqualTo(400);
        assertThat(get("/weather/forecast/Berlin?days=3", null).statusCode()).isEqualTo(401);

        assertThat(UPSTREAM_REQUESTS).isEmpty();
        assertThat(output.getAll()).doesNotContain("tool_call");
    }

    // ── HTTP layer: 401 without the token, 200 with it ─────────────────────────

    @Test
    void requestsWithoutTheToken_get401() throws Exception {
        for (String path : new String[] {"/sse", "/mcp/message", "/weather/current/London", "/weather/forecast/Paris"}) {
            HttpResponse<String> response = get(path, null);

            assertThat(response.statusCode()).as(path).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
        assertThat(get("/weather/current/London", "Bearer wrong-token").statusCode()).isEqualTo(401);

        HttpResponse<String> post = http().send(HttpRequest.newBuilder(uri("/mcp/message?sessionId=none"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(post.statusCode()).isEqualTo(401);

        assertThat(UPSTREAM_REQUESTS).isEmpty();
    }

    @Test
    void requestsWithTheToken_get200_andHealthNeedsNoToken() throws Exception {
        HttpResponse<String> health = get("/weather/health", null);
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("UP");

        HttpResponse<String> current = get("/weather/current/London", "Bearer " + AUTH_TOKEN);
        assertThat(current.statusCode()).isEqualTo(200);
        assertThat(current.body()).contains("Current weather in London, GB");

        assertThat(get("/weather/forecast/Berlin?days=9", "Bearer " + AUTH_TOKEN).statusCode()).isEqualTo(400);
    }

    @Test
    void foreignOrigin_gets403_andLocalhostOriginIsAnsweredAsBefore() throws Exception {
        HttpResponse<String> foreign = getWithOrigin("/weather/current/London", "http://evil.example");
        assertThat(foreign.statusCode()).isEqualTo(403);
        assertThat(foreign.body()).doesNotContain("evil.example");
        assertThat(UPSTREAM_REQUESTS).isEmpty();

        HttpResponse<String> local = getWithOrigin("/weather/current/London", "http://localhost:3000");
        assertThat(local.statusCode()).isEqualTo(200);
        assertThat(local.body()).contains("Current weather in London, GB");
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private McpSyncClient connect(String token) {
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder("http://localhost:" + port)
                .sseEndpoint("/sse")
                .customizeRequest(request -> request.header("Authorization", "Bearer " + token))
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(20))
                .initializationTimeout(Duration.ofSeconds(20))
                .build();
        client.initialize();
        return client;
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(content -> ((McpSchema.TextContent) content).text())
                .collect(Collectors.joining("\n"));
    }

    private HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> get(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithOrigin(String path, String origin) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET()
                .header("Authorization", "Bearer " + AUTH_TOKEN)
                .header("Origin", origin)
                .build();
        return http().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer startFakeOpenWeatherMap() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/data/2.5/weather", exchange -> respond(exchange, """
                    {"name": "London", "sys": {"country": "GB"},
                     "weather": [{"description": "overcast clouds"}],
                     "main": {"temp": 15.0, "feels_like": 13.5, "temp_min": 12.0, "temp_max": 17.0,
                              "humidity": 80, "pressure": 1012},
                     "wind": {"speed": 5.1}, "visibility": 9000}
                    """));
            server.createContext("/data/2.5/forecast", exchange -> respond(exchange, forecastJson()));
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the fake OpenWeatherMap server", e);
        }
    }

    private static void respond(HttpExchange exchange, String json) throws IOException {
        URI requestUri = exchange.getRequestURI();
        UPSTREAM_REQUESTS.add(requestUri.getRawPath() + "?" + requestUri.getRawQuery());
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (exchange) {
            exchange.getResponseBody().write(body);
        }
    }

    /** Eight 3-hour slots for 2023-06-10 UTC, from 8°C at night to 21°C in the afternoon. */
    private static String forecastJson() {
        double[] temps = {10.0, 9.0, 8.0, 12.0, 17.0, 21.0, 19.0, 14.0};
        long firstSlot = 1686355200L; // 2023-06-10T00:00:00Z
        StringBuilder slots = new StringBuilder();
        for (int i = 0; i < temps.length; i++) {
            slots.append(i == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT,
                    "{\"dt\": %d, \"main\": {\"temp\": %.1f, \"temp_min\": %.1f, \"temp_max\": %.1f},"
                            + " \"weather\": [{\"description\": \"clear sky\"}]}",
                    firstSlot + i * 3L * 3600, temps[i], temps[i], temps[i]));
        }
        return "{\"list\": [" + slots + "], \"city\": {\"name\": \"Berlin\", \"country\": \"DE\", \"timezone\": 0}}";
    }
}
