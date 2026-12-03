package dev.akanksha.snapsort.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared parsing of model replies: strips a markdown code fence, then reads JSON. */
final class ModelJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ModelJson() {
    }

    /** Returns the parsed JSON, or null when the text is not parseable. */
    static JsonNode parse(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            s = nl < 0 ? "" : s.substring(nl + 1);
            int end = s.lastIndexOf("```");
            if (end >= 0) {
                s = s.substring(0, end);
            }
            s = s.strip();
        }
        try {
            return JSON.readTree(s);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
