package dev.akanksha.snapsort.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.akanksha.snapsort.config.SnapSortProperties;

@RestController
class InfoController {

    private final SnapSortProperties props;
    private final boolean aiConfigured;

    InfoController(SnapSortProperties props, @Value("${spring.ai.google.genai.api-key:}") String apiKey) {
        this.props = props;
        // Only whether a key exists is ever exposed, never the key itself.
        this.aiConfigured = apiKey != null && !apiKey.isBlank();
    }

    record Info(String model, int maxImagesPerRequest, int visitorDailyImages, boolean aiConfigured) {
    }

    @GetMapping("/api/info")
    Info info() {
        return new Info(props.model(), props.maxImagesPerRequest(), props.visitorDailyImages(), aiConfigured);
    }
}
