# Security notes

One page. It tells an agent and a reviewer what matters in this repo. The Security section of `README.md` lists each control with its default and its limits.

## What is worth protecting

- The owner's OpenWeatherMap API key. It is read from `OPENWEATHERMAP_API_KEY` and sent to OpenWeatherMap as the `appid` query parameter on every upstream call. Whoever can call a tool spends that key's quota.
- The shared bearer token in `MCP_AUTH_TOKEN`, when one is set. It is the only thing between a caller and the tools.
- The tool result. An AI agent reads it and may act on it, so it should be the weather text this server builds and nothing else.
- The audit lines. One is written for each call that reaches a tool. They are the only record of use.
- The CI workflow and the agent files (`AGENTS.md`, `CLAUDE.md`). They decide what runs on a pull request and what an agent is told.

## Who might attack, and how

- Anyone who can reach the port. With no token set they can call both tools. They can also flood the server to use up the key's quota, or to guess the token.
- A caller, or an agent passing on text it read somewhere, that sends a crafted `city`: extra query parameters such as `London&units=imperial`, control characters to forge a log line, or a very long value.
- A web page open in the user's browser that sends requests to the server on localhost.
- A changed or spoofed upstream response. City names and weather descriptions from OpenWeatherMap go into the tool result.
- A pull request that weakens a test, loosens the workflow, or adds a dependency under a look-alike name.

## What must never happen

- The API key or the bearer token appears in a log line, an error message, a tool result or a commit.
- A `city` value changes the upstream request beyond the value of its `q` parameter.
- A request gets past the rate limit or the token check while that control is on. Only `GET` and `HEAD` on `/weather/health` are open to everyone.
- The server calls a host other than the one in `openweathermap.base-url`, or takes that host from a request.
- A test or a CI run calls the real OpenWeatherMap or needs a real key.
- The workflow gets a secret or a write permission without the owner agreeing to it.

## Where the trust boundaries are

- Inbound HTTP is untrusted: the MCP endpoints `/sse` and `/mcp/message`, and the REST test endpoints under `/weather`. `OriginCheckFilter` runs first and answers 403 for a foreign `Origin`. `RateLimitFilter` runs next and counts by connection address. It ignores forwarding headers. `BearerTokenAuthFilter` runs next when a token is set.
- Tool arguments are untrusted. `WeatherService` checks `city` and `days` before any upstream call. The city and the key go into the URL as template variables, so they are percent-encoded.
- Outbound calls go to one configured base URL, over HTTPS by default, with a 2 second connect timeout and a 5 second read timeout. The response is parsed into the `model` classes. Its text is not checked beyond that.
- Environment variables and `application.properties` are trusted. Whoever sets them owns the server.
- The log is a boundary too. Audit lines have control characters replaced and the key removed, and the log pattern masks any `appid=` value.
- CI builds and tests the code of every pull request, which can come from a fork. The job has a read-only token, the workflow uses no repository secrets, and every action is pinned to a commit. The key in the workflow is the placeholder `test-key`.

## Known gaps

- No authentication by default, one shared token with no users or expiry, no TLS, an `Origin` check that lets requests without the header through and does not replace the token, an in-memory rate limiter, and the deprecated HTTP+SSE transport. The Limits list in `README.md` explains each one.
- Text from OpenWeatherMap (city name, country, description) is copied into the tool result as it is. A hostile response could carry instructions aimed at the agent.
- With the `dev` profile, DEBUG lines from `WeatherService` and from Spring log the city without the clean-up an audit line gets. A Unicode line separator in it reaches those lines unchanged.
- The key travels in the request URL, because that is how this OpenWeatherMap API takes it. It can show up in logs on the far side of this server.
- An audit line does not say who called. Requests answered with 401 or 429 leave no line.
- No Dependabot update config, dependency lock or checksum check in this repo, and no CI step that fails on a known vulnerability. Maven takes versions from the Spring Boot parent and the Spring AI BOM. The Docker base images are tags, not digests.
- Since 27 December 2026 a rule on `main` needs a pull request and a passing `Build & Test` check, for the owner too. It asks for no approving review, so the owner can merge their own pull request once the check passes, and the owner can change or remove the rule. A pull request that edits the CI workflow runs its own version of the check.
- The layering test checks which packages use which, and file length. It does not check what the code does.
- No issue is open for these gaps yet.
