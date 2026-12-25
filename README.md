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
docker-compose up --build
```

**Connect Claude Code:**

```bash
claude mcp add --transport sse weather-bridge http://localhost:8080/sse
```

Then ask: *"What's the weather in New York?"*

Out of the box the server has no authentication and Docker Compose publishes it on `127.0.0.1` only. To require a token, see [Security](#security).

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

If `MCP_AUTH_TOKEN` is set, add `-H "Authorization: Bearer $MCP_AUTH_TOKEN"` to these two calls. The health check needs no token.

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
│   ├── security/
│   │   ├── BearerTokenAuthFilter.java     # Optional bearer token (MCP_AUTH_TOKEN)
│   │   ├── RateLimitFilter.java           # 429 above the per-client limit
│   │   ├── ClientRateLimiter.java         # In-memory token bucket
│   │   └── OpenPaths.java                 # The health check, open to everyone
│   ├── audit/
│   │   └── ToolAuditLog.java              # One log line per call that reaches a tool
│   └── exception/
│       ├── WeatherServiceException.java
│       └── GlobalExceptionHandler.java
├── src/main/resources/
│   ├── application.properties             # Server + MCP + API configuration
│   ├── application-dev.properties         # Debug logging profile
│   └── logback-spring.xml                 # Log pattern, masks the API key
├── src/test/                              # Tests (mocked or local upstream, no live API calls)
├── claude-config/                         # Client set-up notes (Claude Code, Claude Desktop)
├── Dockerfile                             # Multi-stage build
├── docker-compose.yml
└── .github/workflows/ci.yml               # GitHub Actions
```

---

## Development

```bash
# Run tests (no API key needed: the upstream is a mock or a local server)
mvn test

# Build a fat JAR
mvn clean package -DskipTests

# Run with debug logging
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

`make check` runs everything CI runs: a clean build, every test and the layering rules in `ArchitectureTest`. It needs Java 21 and Maven, and no API key.

The OpenWeatherMap key is sent in the request URL as `appid`. The `dev` profile keeps the HTTP client loggers at INFO, and the log pattern masks any `appid=` value, so the key is not written to the log. `DevProfileLoggingTest` checks this.

---

## Environment Variables

| Variable | Required | Description |
|----------|----------|-------------|
| `OPENWEATHERMAP_API_KEY` | Yes | API key from [openweathermap.org](https://openweathermap.org/api) |
| `MCP_AUTH_TOKEN` | No | Shared bearer token. When set, requests need `Authorization: Bearer <token>`. See [Security](#security). |
| `MCP_RATE_LIMIT_PER_MINUTE` | No | Requests per minute allowed per remote address. Default `60`, also when it is set but empty. `0` turns the limit off. |

---

## Security

The server spends its owner's OpenWeatherMap API key for whoever calls it. The controls below limit who can do that and leave a record. They are small, and the limits are listed after them.

```mermaid
graph LR
    C["MCP client"] --> RL["Rate limit\nper remote address"]
    RL -->|"over the limit: 429"| X1(["rejected"])
    RL --> AU["Bearer token\nif MCP_AUTH_TOKEN is set"]
    AU -->|"missing or wrong: 401"| X2(["rejected"])
    AU --> T["Tool call\nvalidate input, audit line"]
    T -->|"encoded URL, timeouts"| OWM[("OpenWeatherMap")]
```

### Controls

| Control | What it does | Default |
|---------|--------------|---------|
| Bearer token | When `MCP_AUTH_TOKEN` is set, every request except a `GET` or `HEAD` of `/weather/health` must carry `Authorization: Bearer <token>`. That covers the MCP endpoints (`/sse`, `/mcp/message`) and the REST test endpoints. Without it the answer is 401. The comparison is constant-time. | Off. The server logs a warning at start-up when it runs without a token. |
| Rate limit | A token bucket per remote address. A client can use its whole budget in one burst, and the budget refills evenly over a minute, so a new client can make up to about twice the limit in its first minute. Above the limit the answer is 429 with a `Retry-After` header. It runs before the token check, so requests with a wrong token count as well. The health check is not limited. | 60 requests a minute. Set `MCP_RATE_LIMIT_PER_MINUTE` to change it, `0` turns it off. |
| Audit log | One INFO line for each call that reaches a tool, over MCP or the REST test endpoints: the tool name, the arguments that passed validation, the outcome and the duration. A call with a missing or out-of-range argument is included. The limits below list the calls that leave no line. | On. |
| Localhost binding | `docker-compose.yml` publishes the port on `127.0.0.1` only. | On, for Docker Compose only. |
| Input validation | `city` and `days` are checked before any upstream call, and the city is percent-encoded in the upstream URL. | On. |
| Upstream timeouts | Connect 2 seconds, read 5 seconds. | On. |
| API key handling | The key is read from the environment. The query string of the request URL, which carries the key, is never put in an error message or a log line. Audit lines have the key removed, and the log pattern masks any `appid=` value. | On. |

Run with a token:

```bash
export MCP_AUTH_TOKEN="$(openssl rand -hex 32)"
docker-compose up --build        # or: mvn spring-boot:run

claude mcp add --transport sse weather-bridge http://localhost:8080/sse \
  --header "Authorization: Bearer $MCP_AUTH_TOKEN"
```

An audit line looks like this:

```
tool_call tool=getForecast args={city="Berlin", days=3} outcome=ok duration_ms=142
tool_call tool=getForecast args={city="Berlin"} outcome=client_error duration_ms=0 reason="Forecast days must be between 1 and 5, received: 9"
```

`outcome` is one of `ok`, `client_error`, `upstream_error` or `error`.

### Limits

- **One shared token.** There are no users, roles, scopes or expiry. Anyone who has the token has full access, and changing it needs a restart. It is not the OAuth-based authorisation that the MCP specification describes for HTTP transports.
- **No TLS.** The server speaks plain HTTP. Off localhost, the token and the data travel in clear text unless a reverse proxy adds TLS in front.
- **Off by default.** Without `MCP_AUTH_TOKEN` there is no authentication at all, only the start-up warning.
- **Localhost binding is Docker Compose only.** Started with Maven or `java -jar`, the server listens on all network interfaces. Set `SERVER_ADDRESS=127.0.0.1` to change that.
- **The rate limiter is in memory.** Its state is lost on restart and is not shared between instances. It counts per remote address, so callers behind the same proxy or NAT share one budget. Forwarding headers such as `X-Forwarded-For` are ignored, because a caller can set them to anything. `application.properties` sets `server.forward-headers-strategy=none` for this, since Spring Boot trusts those headers by default on Kubernetes and some other platforms. It tracks at most 10,000 addresses at a time. Beyond that a new address replaces the one that has been quiet the longest, which starts with a full budget if it comes back. A caller with many addresses gets a budget for each of them. It limits requests to this server, not calls to OpenWeatherMap as such.
- **Some rejected calls are not audited.** There is no audit line for a request answered with 401 or 429, for an unknown tool name, or for a `days` value that cannot be read as a whole number, such as `"abc"` or `2.7`. None of these reach OpenWeatherMap.
- **The audit log is an ordinary log line.** It goes to standard output with the rest of the application log. It is not tamper-evident and is not shipped anywhere. It does not say who called: every caller shares one token, and the line carries no client address.
- **No `Origin` header check.** The MCP specification asks HTTP servers to validate `Origin` to stop DNS rebinding from a web page. This server does not. With a token set, such a page would also need the token.
- **Deprecated transport.** The server speaks HTTP+SSE only. The MCP specification deprecated that transport in revision 2025-03-26 and replaced it with Streamable HTTP. Moving to Streamable HTTP needs a newer Spring AI than the 1.0.3 used here. That is not done.
- **Tested by this repository's own tests only.** `McpEndpointIntegrationTest` and `RateLimitIntegrationTest` cover the 401, 200 and 429 paths and a full MCP tool call. Nobody outside the project has reviewed or attacked it.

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
