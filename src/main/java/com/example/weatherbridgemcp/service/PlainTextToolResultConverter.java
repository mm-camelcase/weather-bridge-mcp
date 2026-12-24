package com.example.weatherbridgemcp.service;

import org.springframework.ai.tool.execution.ToolCallResultConverter;

import java.lang.reflect.Type;

/**
 * Returns a tool's text result as it is.
 *
 * <p>The default Spring AI converter serialises the return value to JSON. For a
 * {@code String} that wraps the text in quotes and turns every line break into the
 * two characters {@code \n}, so an MCP client receives one long escaped line.
 * The weather tools already return finished text, so it is passed through unchanged.
 */
public class PlainTextToolResultConverter implements ToolCallResultConverter {

    @Override
    public String convert(Object result, Type returnType) {
        return result == null ? "" : result.toString();
    }
}
