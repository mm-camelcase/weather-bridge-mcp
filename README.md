<h1 align="center">Weather Bridge MCP</h1>

<p align="center">
  <strong>Live weather tools for AI agents.</strong><br>
  An MCP server in Java 21 and Spring AI: current conditions and a forecast of up to five days.
</p>

<p align="center">
  <a href="https://github.com/mm-camelcase/weather-bridge-mcp/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/mm-camelcase/weather-bridge-mcp/actions/workflows/ci.yml/badge.svg"></a>
  <img alt="Java" src="https://img.shields.io/badge/Java-orange?logo=openjdk&logoColor=white">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring_Boot-6DB33F?logo=springboot&logoColor=white">
  <img alt="Spring AI" src="https://img.shields.io/badge/Spring_AI-6DB33F?logo=spring&logoColor=white">
</p>

<p align="center">
  <a href="#run-it">Run it</a> ·
  <a href="#tools">Tools</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#security">Security</a> ·
  <a href="#limits">Limits</a> ·
  <a href="AGENTS.md">For agents</a>
</p>

**Status:** working demo. It runs on your machine. It speaks the HTTP+SSE transport only, which the MCP specification has deprecated. See [Limits](#limits).

**Stack:** Java 21, Spring Boot 3.4, Spring AI 1.0, Docker. The data comes from [OpenWeatherMap](https://openweathermap.org/api).

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/flow-dark.svg">
    <img src="docs/flow-light.svg" width="556" alt="Animated diagram. On the left the agent, an MCP client, sends a tool call. In the middle Weather Bridge MCP passes the call through a rate limit and a bearer token check, then into one of two tools: input checks, the upstream call and the answer. A request over the limit of 60 a minute goes back to the agent with a 429. The bearer token step is drawn dashed because it is off by default: when a token is set, a request without it goes back with a 401. Invalid input goes back as an error before anything is sent upstream. At the upstream call a request goes to the OpenWeatherMap REST API and the call waits, with a 2 second connect timeout and a 5 second read timeout. A city that is not found or an upstream error goes back to the agent as an error. Otherwise the answer goes back as a plain-text summary. Each call that reaches a tool writes one line to the audit log. A 429 or a 401 leaves no audit line.">
  </picture>
</p>

The dots are illustrations, not a replay of real calls. [How it works](#how-it-works) and [Security](#security) say the same in text.

Ask an agent "What's the weather in Tokyo?" and it calls `getCurrentWeather("Tokyo")`:

```text
Current weather in Tokyo, JP:
  Conditions:   Scattered clouds
  Temperature:  18.0°C (feels like 17.2°C)
  Min / Max:    16.5°C / 19.4°C
  Humidity:     60%
  Wind:         3.2 m/s
  Pressure:     1015 hPa
  Visibility:   10,000 m
```

The layout is what the code prints. The values are examples, not live data.

## What it shows

- **Tools as plain Java methods.** Two `@Tool` methods in [`WeatherService.java`](src/main/java/com/example/weatherbridgemcp/service/WeatherService.java). Spring AI serves them as MCP tools.
- **Small safety controls, with their limits written down.** An optional bearer token, a rate limit per client and one audit line per tool call. See [`security/`](src/main/java/com/example/weatherbridgemcp/security/) and [`ToolAuditLog.java`](src/main/java/com/example/weatherbridgemcp/audit/ToolAuditLog.java).
- **Tested through a real MCP client.** [`McpEndpointIntegrationTest`](src/test/java/com/example/weatherbridgemcp/McpEndpointIntegrationTest.java) makes a full tool call. [`ArchitectureTest`](src/test/java/com/example/weatherbridgemcp/ArchitectureTest.java) checks the layering rules.

## Run it

You need Docker and a free [OpenWeatherMap API key](https://openweathermap.org/api).

```bash
git clone https://github.com/mm-camelcase/weather-bridge-mcp.git
cd weather-bridge-mcp
cp .env.example .env           # add your OPENWEATHERMAP_API_KEY
docker-compose up --build
```

Connect Claude Code:

```bash
claude mcp add --transport sse weather-bridge http://localhost:8080/sse
```

Then ask: *"What's the weather in New York?"*

> [!WARNING]
> Out of the box the server has no authentication and Docker Compose publishes it on `127.0.0.1` only. To require a token, see [Security](#security).

See [`claude-config/README.md`](claude-config/README.md) for where Claude Code stores this, how to check the connection, and what applies to Claude Desktop.

<details>
<summary><strong>Run it without Docker</strong></summary>

You need Java 21 or later and Maven 3.9 or later.

```bash
cp .env.example .env
# edit .env — set OPENWEATHERMAP_API_KEY=your_key_here
set -a; . ./.env; set +a       # export every variable in .env
mvn spring-boot:run
```

Or set the property directly:

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--openweathermap.api-key=your_key_here
```

Check the server is up:

```bash
curl http://localhost:8080/weather/health
# → {"status":"UP","service":"weather-bridge-mcp"}
```

Try a tool with no MCP client:

```bash
curl "http://localhost:8080/weather/current/London"
curl "http://localhost:8080/weather/forecast/Paris?days=3"
```

If `MCP_AUTH_TOKEN` is set, add `-H "Authorization: Bearer $MCP_AUTH_TOKEN"` to these two calls. The health check needs no token.

</details>

## Tools

| Tool | What it returns | Parameters |
| --- | --- | --- |
| `getCurrentWeather` | Current conditions for a city | `city`, for example `"London"` or `"Paris,FR"` |
| `getForecast` | Minimum and maximum temperature per calendar date | `city`, `days` (1 to 5) |

Both tools return a plain-text summary that the AI model uses to write its answer.

"3-day forecast for Berlin?" becomes `getForecast("Berlin", 3)`:

```text
3-day forecast for Berlin, DE (dates in the city's local time, UTC+02:00):

  2026-04-09:  min 9.4°C / max 12.1°C, Light rain (partial day: 3 of 8 slots, from 17:00)
  2026-04-10:  min 4.8°C / max 13.6°C, Scattered clouds
  2026-04-11:  min 6.2°C / max 15.0°C, Clear sky

Min and max are taken across the 3-hour forecast slots that fall on each date.
```

<details>
<summary><strong>How <code>getForecast</code> builds its answer</strong></summary>

- OpenWeatherMap returns the forecast as 3-hour slots. The server groups the slots by calendar date, using the city's UTC offset from the API response. If the response has no offset, it groups in UTC.
- For each date it reports the lowest and highest temperature across that date's slots, and the conditions that appear in most slots.
- Day 1 is the first date that still has forecast slots. That is normally today in the city's local time. Once the last slot of the day has passed, it is tomorrow.
- The first date only covers the slots still to come, so it can be a partial day. The line says how many slots it covers.

</details>

<details>
<summary><strong>Input rules, for both tools</strong></summary>

- `city` must not be blank, is trimmed, can be at most 100 characters and must not contain control characters.
- `days` is required and must be between 1 and 5. The REST test endpoint uses 3 when it is left out.
- A broken rule returns an error that names the rule, and no request is sent to OpenWeatherMap. Over the REST test endpoints the status is 400.
- A `days` value that cannot be read as a whole number, such as `2.7`, `"abc"` or `99999999999`, fails before these checks. The client still gets an error and no request is sent, but over MCP the text is Java's own conversion message, for example `Rounding necessary`.

</details>

## How it works

```mermaid
flowchart LR
    agent(["Agent<br/>Claude Code or another MCP client"])
    subgraph server["Weather Bridge MCP, Spring Boot on port 8080"]
        direction LR
        rl["Rate limit<br/>per remote address"]
        auth["Bearer token<br/>if MCP_AUTH_TOKEN is set"]
        mcp["MCP server<br/>/sse and /mcp/message"]
        tools["WeatherService<br/>two @Tool methods"]
        rl --> auth --> mcp --> tools
    end
    owm[("OpenWeatherMap<br/>REST API")]
    agent -->|"HTTP+SSE"| rl
    tools -->|"HTTPS"| owm
```

One request, end to end:

```mermaid
sequenceDiagram
    actor Dev as Developer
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

## Configuration

| Variable | Required | What it does |
| --- | --- | --- |
| `OPENWEATHERMAP_API_KEY` | Yes | API key from [openweathermap.org](https://openweathermap.org/api) |
| `MCP_AUTH_TOKEN` | No | Shared bearer token. When set, requests need `Authorization: Bearer <token>`. |
| `MCP_ALLOWED_ORIGINS` | No | Comma-separated browser origins accepted besides localhost, for example `https://app.example.com`. Empty by default. |
| `MCP_RATE_LIMIT_PER_MINUTE` | No | Requests per minute allowed per remote address. Default `60`, also when it is set but empty. `0` turns the limit off. |

Calls to OpenWeatherMap have a connect timeout of 2 seconds and a read timeout of 5 seconds. Change them with `openweathermap.connect-timeout` and `openweathermap.read-timeout` in `application.properties`. A call that times out, or an upstream 5xx response, is returned as an upstream error (502 on the REST test endpoints).

## Security

The server spends its owner's OpenWeatherMap API key for whoever calls it. The controls below limit who can do that and leave a record. They are small, and the [limits](#limits) are listed after them.

| Control | Default |
| --- | --- |
| Origin check | On |
| Bearer token | Off |
| Rate limit | 60 requests a minute |
| Audit log | On |
| Localhost binding | On, for Docker Compose only |
| Input validation | On |
| Upstream timeouts | On |
| API key handling | On |

<details>
<summary><strong>What each control does</strong></summary>

- **Origin check. On.** Stops DNS rebinding from a web page. A request without an `Origin` header passes. Otherwise the origin must be an `http` or `https` origin on `localhost`, `127.0.0.1` or `[::1]` (any port), or match an entry in `MCP_ALLOWED_ORIGINS` (comma-separated, same scheme, host and port, letter case ignored). Anything else, including `Origin: null`, gets 403. It runs before the rate limit and the token check. The health check is not checked.
- **Bearer token. Off by default.** When `MCP_AUTH_TOKEN` is set, every request except a `GET` or `HEAD` of `/weather/health` must carry `Authorization: Bearer <token>`. That covers the MCP endpoints (`/sse`, `/mcp/message`) and the REST test endpoints. Without it the answer is 401. The comparison is constant-time. The server logs a warning at start-up when it runs without a token.
- **Rate limit. 60 requests a minute by default.** A token bucket per remote address. A client can use its whole budget in one burst, and the budget refills evenly over a minute, so a new client can make up to about twice the limit in its first minute. Above the limit the answer is 429 with a `Retry-After` header. It runs before the token check, so requests with a wrong token count as well. The health check is not limited.
- **Audit log. On.** One INFO line for each call that reaches a tool, over MCP or the REST test endpoints: the tool name, the arguments that passed validation, the outcome and the duration. A call with a missing or out-of-range argument is included.
- **Localhost binding. On, for Docker Compose only.** `docker-compose.yml` publishes the port on `127.0.0.1` only.
- **Input validation. On.** `city` and `days` are checked before any upstream call, and the city is percent-encoded in the upstream URL.
- **Upstream timeouts. On.** Connect 2 seconds, read 5 seconds.
- **API key handling. On.** The key is read from the environment. The query string of the request URL, which carries the key, is never put in an error message or a log line. Audit lines have the key removed, and the log pattern masks any `appid=` value.

</details>

Run with a token:

```bash
export MCP_AUTH_TOKEN="$(openssl rand -hex 32)"
docker-compose up --build        # or: mvn spring-boot:run

claude mcp add --transport sse weather-bridge http://localhost:8080/sse \
  --header "Authorization: Bearer $MCP_AUTH_TOKEN"
```

An audit line looks like this:

```text
tool_call tool=getForecast args={city="Berlin", days=3} outcome=ok duration_ms=142
tool_call tool=getForecast args={city="Berlin"} outcome=client_error duration_ms=0 reason="Forecast days must be between 1 and 5, received: 9"
```

`outcome` is one of `ok`, `client_error`, `upstream_error` or `error`.

## Limits

- **One shared token.** There are no users, roles, scopes or expiry. Anyone who has the token has full access, and changing it needs a restart. It is not the OAuth-based authorisation that the MCP specification describes for HTTP transports.
- **No TLS.** The server speaks plain HTTP. Off localhost, the token and the data travel in clear text unless a reverse proxy adds TLS in front.
- **Off by default.** Without `MCP_AUTH_TOKEN` there is no authentication at all, only the start-up warning.
- **Localhost binding is Docker Compose only.** Started with Maven or `java -jar`, the server listens on all network interfaces. Set `SERVER_ADDRESS=127.0.0.1` to change that.
- **The rate limiter is in memory.** Its state is lost on restart and is not shared between instances. It counts per remote address, so callers behind the same proxy or NAT share one budget. Forwarding headers such as `X-Forwarded-For` are ignored, because a caller can set them to anything. `application.properties` sets `server.forward-headers-strategy=none` for this, since Spring Boot trusts those headers by default on Kubernetes and some other platforms. It tracks at most 10,000 addresses at a time. Beyond that a new address replaces the one that has been quiet the longest, which starts with a full budget if it comes back. A caller with many addresses gets a budget for each of them. It limits requests to this server, not calls to OpenWeatherMap as such.
- **Some rejected calls are not audited.** There is no audit line for a request answered with 401 or 429, for an unknown tool name, or for a `days` value that cannot be read as a whole number, such as `"abc"` or `2.7`. None of these reach OpenWeatherMap.
- **The audit log is an ordinary log line.** It goes to standard output with the rest of the application log. It is not tamper-evident and is not shipped anywhere. It does not say who called: every caller shares one token, and the line carries no client address.
- **The `Origin` check is not authentication.** A request without an `Origin` header passes, because command-line clients send none, and so does any non-browser caller. A browser also leaves the header off a plain `GET` from a page on the same origin. The check does not replace the token.
- **Deprecated transport.** The server speaks HTTP+SSE only. The MCP specification deprecated that transport in revision 2025-03-26 and replaced it with Streamable HTTP. Moving to Streamable HTTP needs a newer Spring AI than the 1.0.3 used here. That is not done.
- **Tested by this repository's own tests only.** `McpEndpointIntegrationTest` and `RateLimitIntegrationTest` cover the 401, 200 and 429 paths and a full MCP tool call. Nobody outside the project has reviewed or attacked it.

## Work on it

```bash
make check
```

`make check` runs everything CI runs: a clean build, every test and the layering rules in `ArchitectureTest`. It needs Java 21 and Maven, and no API key.

```bash
mvn test                                             # tests only, no API key needed
mvn clean package -DskipTests                        # build a fat JAR
mvn spring-boot:run -Dspring-boot.run.profiles=dev   # run with debug logging
```

The OpenWeatherMap key is sent in the request URL as `appid`. The `dev` profile keeps the HTTP client loggers at INFO, and the log pattern masks any `appid=` value, so the key is not written to the log. `DevProfileLoggingTest` checks this.

Coding agents: read [`AGENTS.md`](AGENTS.md) first. It has the commands, the layering rules and the limits for this repo.

## Related

- [Model Context Protocol documentation](https://modelcontextprotocol.io/docs)
- [Spring AI MCP server reference](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server-boot-starter-docs.html)
- [OpenWeatherMap API documentation](https://openweathermap.org/api)
- [Claude Code: connect to tools with MCP](https://code.claude.com/docs/en/mcp)
- [MCP guide: connect to local MCP servers (Claude Desktop)](https://modelcontextprotocol.io/docs/develop/connect-local-servers)
- [MCP guide: connect to remote MCP servers (custom connectors)](https://modelcontextprotocol.io/docs/develop/connect-remote-servers)

## Licence

[MIT](LICENSE) © 2025 mm-camelcase
