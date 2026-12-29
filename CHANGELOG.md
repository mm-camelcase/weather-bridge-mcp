# Changelog

All notable changes to this project will be documented here.
Format follows [Keep a Changelog](https://keepachangelog.com/en/1.0.0/).
This project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed
- `getForecast` reported one 3-hour slot per day and labelled its values as the daily minimum and maximum. It now groups the slots by calendar date in the city's local time and reports the real minimum and maximum for each date. The first date is marked when it is a partial day. A slot without a minimum or maximum uses its own temperature, and a slot without a temperature is skipped.
- The city was not encoded in the OpenWeatherMap URL. A value such as `London&units=imperial` added upstream query parameters. The URL is now built and encoded with `UriComponentsBuilder`.
- Tool results reached MCP clients as a JSON-encoded string: wrapped in quotes, with every line break turned into the characters `\n`. They are now returned as plain text.
- Upstream 5xx responses, I/O errors and unreadable responses escaped as raw Spring exceptions. They are now mapped to the upstream error (502 on the REST endpoints).
- The `dev` profile logged the full upstream request URL, including the API key, at DEBUG. The HTTP client loggers now stay at INFO and the log pattern masks any `appid` value.
- Version 1.0.0 was dated 2025-05-03 in this file. The code first landed on 2026-04-09.
- On the REST test endpoints, the error message in a WARN log line now gets the same clean-up as an audit line, so a crafted city cannot forge a log line.

### Added
- `Origin` header check, to stop DNS rebinding from a web page. A request without the header passes. Otherwise the origin must be on `localhost`, `127.0.0.1` or `[::1]`, or listed in `MCP_ALLOWED_ORIGINS`, or the answer is 403. The health check is open.
- Optional bearer-token authentication for the MCP endpoints and the REST test endpoints (`MCP_AUTH_TOKEN`). The health check stays open. Without a token the server logs a warning at start-up.
- In-memory rate limit per remote address, 60 requests a minute by default (`MCP_RATE_LIMIT_PER_MINUTE`), answering 429 with `Retry-After`.
- Audit log line for each call that reaches a tool: tool, validated arguments, outcome, duration.
- Tests at the MCP level: the MCP Java SDK client lists and calls the tools over HTTP+SSE against a local stand-in for OpenWeatherMap.
- "Security" section in the README with the controls and their limits.
- Rule on `main`: a change needs a pull request and a passing `Build & Test` check before it can merge. `docs/SECURITY.md` says what the rule does not cover.
- Input validation: `city` must not be blank, is at most 100 characters and has no control characters. `days` is required over MCP and is 1 to 5. Failures are client errors.
- Connect and read timeouts for calls to OpenWeatherMap (`openweathermap.connect-timeout`, `openweathermap.read-timeout`).
- `@ToolParam` descriptions on the tool parameters.
- Tests for all of the above, including forecast fixtures with several slots per day.
- `make check`: one command for a clean build and every test. CI runs the same command.
- `ArchitectureTest`: ArchUnit rules for which package may use which, no package cycles, and a 400-line limit for files under `src/main/java`. ArchUnit 1.5.1 is a new test dependency.
- `AGENTS.md` and `CLAUDE.md` for coding agents, a threat model in `docs/SECURITY.md`, and a pull request template.
- The [code-factory](https://github.com/mm-camelcase/code-factory) pipeline can be started on an issue here. `.github/workflows/factory.yml` calls it at a pinned commit when the repo owner puts the `factory` label on an issue. `.code-factory.json` holds the check command and the low-risk paths: tests and three documentation files. Any other change goes to a person. Practice mode: the pipeline labels a change and a person merges it.

### Changed
- `docker-compose.yml` publishes the port on `127.0.0.1` only.
- CI runs on every pull request, including one stacked on another branch.
- CI pins each action to a commit and gives the workflow token read access only.
- Client set-up notes now give steps for Claude Code, with the documented config file locations. The Claude Desktop JSON example was removed because the official guide does not document that entry. The Linux path for the Claude Desktop config file was corrected.
- The README examples show the text the tools return.
- README reshaped: one fact table at the top, an overview picture, one architecture diagram in place of three, and `Limits` as its own section. No change in behaviour.

## [1.0.0] - 2026-04-09

No Git tag or GitHub release exists for this version. The date is the day the code was merged to `main`.

### Added
- Spring Boot 3.4 MCP server with WebMVC SSE transport
- `getCurrentWeather` MCP tool: current conditions for any city
- `getForecast` MCP tool: 1 to 5 day forecast for any city
- OpenWeatherMap API integration with proper error handling
- REST health endpoint at `GET /weather/health`
- Unit tests with `MockRestServiceServer`
- Multi-stage Docker build
- GitHub Actions CI pipeline
- Claude Desktop and Claude Code configuration examples
