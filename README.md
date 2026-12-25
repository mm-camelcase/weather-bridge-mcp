# Weather Bridge MCP

[![CI](https://github.com/mm-camelcase/weather-bridge-mcp/actions/workflows/ci.yml/badge.svg)](https://github.com/mm-camelcase/weather-bridge-mcp/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk)
![Spring Boot 3.4](https://img.shields.io/badge/Spring_Boot-3.4-6DB33F?logo=springboot)
![Spring AI 1.0](https://img.shields.io/badge/Spring_AI-1.0-6DB33F?logo=spring)
![License MIT](https://img.shields.io/badge/License-MIT-yellow)

A Spring Boot **Model Context Protocol (MCP) server** that bridges live weather data from [OpenWeatherMap](https://openweathermap.org/api) to AI agents. Connect it to **Claude Code**, or to another MCP client that supports the HTTP+SSE transport, and ask weather questions in plain English. The agent picks the tool and the server returns plain text.

"What's the weather in Tokyo?" becomes `getCurrentWeather("Tokyo")`:

```
Current weather in Tokyo, JP:
  Conditions:   Scattered clouds
  Temperature:  18.0°C (feels like 17.2°C)
  Min / Max:    16.5°C / 19.4°C
  Humidity:     60%
  Wind:         3.2 m/s
  Pressure:     1015 hPa
  Visibility:   10,000 m
```

"3-day forecast for Berlin?" becomes `getForecast("Berlin", 3)`:

```
3-day forecast for Berlin, DE (dates in the city's local time, UTC+02:00):

  2026-04-09:  min 9.4°C / max 12.1°C, Light rain (partial day: 3 of 8 slots, from 17:00)
  2026-04-10:  min 4.8°C / max 13.6°C, Scattered clouds
  2026-04-11:  min 6.2°C / max 15.0°C, Clear sky

Min and max are taken across the 3-hour forecast slots that fall on each date.
```

The layout is what the code prints. The values are examples, not live data.

---

## Architecture

```mermaid
graph TB
    subgraph dev["Developer Environment"]
        U(["👤 Developer"])
        CL["Claude Code\nor another MCP client"]
        MC["MCP Client"]
        U -->|natural language| CL
        CL <--> MC
    end

    subgraph server["Weather Bridge MCP  —  Spring Boot :8080"]
        direction TB
        SSE["SSE Transport\n/sse"]
        SRV["MCP Server\n(auto-configured)"]
        TP["WeatherService\n@Tool methods"]
        RT["RestTemplate"]
        SSE --> SRV --> TP --> RT
    end

    OWM[("☁️ OpenWeatherMap\nREST API")]

    MC  -->|"SSE connection"| SSE
    RT  -->|"HTTPS"| OWM
```

---

## MCP Tools

| Tool | Description | Parameters |
|------|-------------|------------|
| `getCurrentWeather` | Current conditions for a city | `city`, for example `"London"` or `"Paris,FR"` |
| `getForecast` | Minimum and maximum temperature per calendar date | `city`, `days` (1 to 5, day 1 is the first date that still has forecast slots, normally today) |

Both tools return a human-readable summary that the AI model uses to compose its response.

How `getForecast` builds its answer:

- OpenWeatherMap returns the forecast as 3-hour slots. The server groups the slots by calendar date, using the city's UTC offset from the API response. If the response has no offset, it groups in UTC.
- For each date it reports the lowest and highest temperature across that date's slots, and the conditions that appear in most slots.
- The forecast starts with the first date that still has forecast slots. That is normally today in the city's local time. Once the last slot of the day has passed, it is tomorrow.
- The first date only covers the slots still to come, so it can be a partial day. The line says how many slots it covers.

Input rules, for both tools:

- `city` must not be blank, is trimmed, can be at most 100 characters and must not contain control characters.
- `days` is required and must be between 1 and 5. The REST test endpoint uses 3 when it is left out.
- A broken rule returns an error that names the rule, and no request is sent to OpenWeatherMap. Over the REST test endpoints the status is 400.
- A `days` value that cannot be read as a whole number, such as `2.7`, `"abc"` or `99999999999`, fails before these checks. The client still gets an error and no request is sent, but over MCP the text is Java's own conversion message, for example `Rounding necessary`.

---

## Quick Start

**With Docker** (no Java needed):

```bash
git clone https://github.com/mm-camelcase/weather-bridge-mcp.git
cd weather-bridge-mcp
cp .env.example .env           # add your OPENWEATHERMAP_API_KEY
docker-compose up
```

**Connect Claude Code:**

```bash
claude mcp add --transport sse weather-bridge http://localhost:8080/sse
```

Then ask: *"What's the weather in New York?"*

See [`claude-config/README.md`](claude-config/README.md) for where Claude Code stores this, how to check the connection, and what applies to Claude Desktop.

---

## Getting Started (without Docker)

### Prerequisites

- Java 21+
- Maven 3.9+
- A free [OpenWeatherMap API key](https://openweathermap.org/api)

### Configuration

```bash
cp .env.example .env
# edit .env — set OPENWEATHERMAP_API_KEY=your_key_here
set -a; . ./.env; set +a       # export every variable in .env
```

Or set the property directly:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--openweathermap.api-key=your_key_here
```

Calls to OpenWeatherMap have a connect timeout of 2 seconds and a read timeout of 5 seconds. Change them with `openweathermap.connect-timeout` and `openweathermap.read-timeout` in `application.properties`. A call that times out, or an upstream 5xx response, is returned as an upstream error (502 on the REST test endpoints).

### Run

```bash
mvn spring-boot:run
```

Verify the server is up:

```bash
curl http://localhost:8080/weather/health
# → {"status":"UP","service":"weather-bridge-mcp"}
```

Manual tool testing (no MCP client needed):

```bash
curl "http://localhost:8080/weather/current/London"
curl "http://localhost:8080/weather/forecast/Paris?days=3"
```

---

## How It Works

### Request Flow

```mermaid
sequenceDiagram
    actor Dev as 👤 Developer
    participant Claude as Claude Code
    participant Client as MCP Client
    participant Server as Weather Bridge MCP
    participant API as OpenWeatherMap

    Dev->>Claude: "What's the weather in Tokyo?"
    Claude->>Client: tool call: getCurrentWeather("Tokyo")
    Client->>Server: SSE POST /mcp/message
    Server->>API: GET /weather?q=Tokyo&units=metric
    API-->>Server: JSON payload
    Server-->>Client: formatted weather summary
    Client-->>Claude: tool result
    Claude-->>Dev: "Tokyo is 18°C, partly cloudy with light winds..."
```

### Application Components

```mermaid
graph LR
    subgraph app["Spring Boot Application"]
        direction TB
        MAIN["WeatherBridgeMcpApplication\n@SpringBootApplication"]
        TCP["ToolCallbackProvider\nMethodToolCallbackProvider"]
        WS["WeatherService\n@Tool getCurrentWeather\n@Tool getForecast"]
        WC["WeatherController\nREST /weather/**"]
        GEH["GlobalExceptionHandler\n@RestControllerAdvice"]
        RT["RestTemplate"]

        MAIN --> TCP
        MAIN --> RT
        TCP --> WS
        WS --> RT
        WC --> WS
    end

    subgraph infra["Auto-configured by spring-ai-starter-mcp-server-webmvc"]
        SSE["SSE Transport\n/sse"]
        MCPSRV["MCP Server"]
        SSE --> MCPSRV --> TCP
    end

    RT --> OWM[("☁️ OpenWeatherMap")]
```

### Data Model

```mermaid
classDiagram
    class WeatherData {
        +String name
        +List~WeatherCondition~ weather
        +MainData main
        +Wind wind
        +Clouds clouds
        +Sys sys
        +Integer visibility
    }
    class MainData {
        +double temp
        +double feelsLike
        +double tempMin
        +double tempMax
        +int humidity
        +int pressure
    }
    class ForecastData {
        +List~ForecastItem~ list
        +City city
    }
    class ForecastItem {
        +MainData main
        +List~WeatherCondition~ weather
        +Wind wind
        +String dtTxt
    }

    WeatherData "1" --> "1" MainData
    WeatherData "1" --> "0..*" WeatherCondition
    ForecastData "1" --> "1..*" ForecastItem
    ForecastItem "1" --> "1" MainData
```

---

## Project Structure

```
weather-bridge-mcp/
├── src/main/java/com/example/weatherbridgemcp/
│   ├── WeatherBridgeMcpApplication.java   # Entry point + bean definitions
│   ├── service/
│   │   ├── WeatherService.java            # @Tool methods + OpenWeatherMap client
│   │   └── PlainTextToolResultConverter.java  # Returns tool results as plain text
│   ├── model/
│   │   ├── WeatherData.java               # Current weather response model
│   │   └── ForecastData.java              # Forecast response model
│   ├── controller/
│   │   └── WeatherController.java         # REST endpoints for manual testing
│   └── exception/
│       ├── WeatherServiceException.java
│       └── GlobalExceptionHandler.java
├── src/main/resources/
│   ├── application.properties             # Server + MCP + API configuration
│   ├── application-dev.properties         # Debug logging profile
│   └── logback-spring.xml                 # Log pattern, masks the API key
├── src/test/                              # Tests (MockRestServiceServer, no live API calls)
├── claude-config/                         # Client set-up notes (Claude Code, Claude Desktop)
├── Dockerfile                             # Multi-stage build
├── docker-compose.yml
└── .github/workflows/ci.yml               # GitHub Actions
```

---

## Development

```bash
# Run tests (no API key needed — uses MockRestServiceServer)
mvn test

# Build a fat JAR
mvn clean package -DskipTests

# Run with debug logging
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

The OpenWeatherMap key is sent in the request URL as `appid`. The `dev` profile keeps the HTTP client loggers at INFO, and the log pattern masks any `appid=` value, so the key is not written to the log. `DevProfileLoggingTest` checks this.

---

## Environment Variables

| Variable | Required | Description |
|----------|----------|-------------|
| `OPENWEATHERMAP_API_KEY` | Yes | API key from [openweathermap.org](https://openweathermap.org/api) |

---

## Resources

- [Model Context Protocol (MCP) Documentation](https://modelcontextprotocol.io/docs)
- [Spring AI MCP Server Reference](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server-boot-starter-docs.html)
- [OpenWeatherMap API Documentation](https://openweathermap.org/api)
- [Claude Code: connect to tools with MCP](https://code.claude.com/docs/en/mcp)
- [MCP guide: connect to local MCP servers (Claude Desktop)](https://modelcontextprotocol.io/docs/develop/connect-local-servers)
- [MCP guide: connect to remote MCP servers (custom connectors)](https://modelcontextprotocol.io/docs/develop/connect-remote-servers)

---

## License

[MIT](LICENSE) © 2025 mm-camelcase
