package dev.akanksha.snapsort;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import dev.akanksha.snapsort.config.SnapSortProperties;

@SpringBootTest(properties = "spring.ai.google.genai.api-key=")
class SnapSortApplicationTests {

    @Autowired
    SnapSortProperties props;

    @Test
    void contextLoadsWithoutGeminiKey() {
        assertThat(props.model()).isEqualTo("gemini-flash-lite-latest");
        assertThat(props.maxImagesPerRequest()).isEqualTo(12);
        assertThat(props.visitorDailyImages()).isEqualTo(300);
        assertThat(props.visitorRequestsPerMinute()).isEqualTo(10);
        assertThat(props.globalDailyRequests()).isEqualTo(450);
        assertThat(props.minConfidence()).isEqualTo(0.5);
    }
}
