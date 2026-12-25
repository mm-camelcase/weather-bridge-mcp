# Connecting an MCP client to Weather Bridge MCP

Start the server first (`mvn spring-boot:run` or `docker-compose up --build`). It listens on `http://localhost:8080` and speaks the MCP HTTP+SSE transport at `/sse`.

The steps below follow the official docs as they read in December 2026. They were not run against a live client for this repository:

- [Claude Code: connect to tools with MCP](https://code.claude.com/docs/en/mcp)
- [MCP guide: connect to local MCP servers](https://modelcontextprotocol.io/docs/develop/connect-local-servers)
- [MCP guide: connect to remote MCP servers](https://modelcontextprotocol.io/docs/develop/connect-remote-servers)

## Claude Code (CLI)

Add the server:

```bash
claude mcp add --transport sse weather-bridge http://localhost:8080/sse
```

If the server runs with `MCP_AUTH_TOKEN` set, pass the token as a header:

```bash
claude mcp add --transport sse weather-bridge http://localhost:8080/sse \
  --header "Authorization: Bearer $MCP_AUTH_TOKEN"
```

Check it:

```bash
claude mcp list
claude mcp get weather-bridge
```

Inside a Claude Code session, `/mcp` shows the server status. Then ask a weather question, for example "Give me a 3-day forecast for Berlin."

Remove it:

```bash
claude mcp remove weather-bridge
```

### Where Claude Code stores the entry

`claude mcp add` writes the entry for you. The file depends on the scope:

| Scope | Flag | File |
|-------|------|------|
| Local (default) | none | `~/.claude.json`, under the current project's path |
| User | `--scope user` | `~/.claude.json` |
| Project | `--scope project` | `.mcp.json` in the project root |

### About the SSE transport

The Claude Code docs mark the SSE transport as deprecated and recommend HTTP servers where available. This server only offers HTTP+SSE today, so `--transport sse` is the right flag. Moving it to Streamable HTTP needs a newer Spring AI version and has not been done.

## Claude Desktop

Claude Desktop reads `claude_desktop_config.json`:

| Platform | Path |
|----------|------|
| macOS    | `~/Library/Application Support/Claude/claude_desktop_config.json` |
| Windows  | `%APPDATA%\Claude\claude_desktop_config.json` |
| Linux    | `~/.config/Claude/claude_desktop_config.json` |

The entries the MCP guide documents for that file start a local program with `command` and `args` and talk to it over stdio. This server has no stdio mode, so it cannot be added that way. An earlier version of this page showed a `"type": "sse"` entry for that file. The guide does not document such an entry, so it has been removed.

Claude Desktop adds remote servers as custom connectors: Settings, then Connectors, then Add custom connector. The MCP guide describes these as servers hosted on the internet and reached over `https`. This repository has not been tested as a custom connector, and no hosted copy of it exists.
