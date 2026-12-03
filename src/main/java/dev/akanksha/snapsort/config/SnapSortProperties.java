package dev.akanksha.snapsort.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** All tunable limits in one place; defaults match the demo-deployment budget. */
@ConfigurationProperties(prefix = "snapsort")
public record SnapSortProperties(
        @DefaultValue("gemini-flash-lite-latest") String model,
        @DefaultValue("12") int maxImagesPerRequest,
        @DefaultValue("300") int visitorDailyImages,
        @DefaultValue("10") int visitorRequestsPerMinute,
        @DefaultValue("450") int globalDailyRequests,
        @DefaultValue("0.5") double minConfidence,
        @DefaultValue("40") int visitorDailyRequests) {
}
