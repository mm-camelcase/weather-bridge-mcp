package com.example.weatherbridgemcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code MCP_RATE_LIMIT_PER_MINUTE=} (set but empty) must not stop start-up. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "openweathermap.api-key=test-key",
        "openweathermap.base-url=http://127.0.0.1:9/unused",
        "MCP_RATE_LIMIT_PER_MINUTE="
})
@ExtendWith(OutputCaptureExtension.class)
class EmptyRateLimitVariableTest {

    @Test
    void theServerStartsWithTheDefaultLimit(CapturedOutput output) {
        assertThat(output.getAll()).contains("Rate limit is ON: 60 requests per minute per remote address.");
    }
}
