package dev.akanksha.snapsort.ai;

import java.util.List;

/** One batch to classify. Images carry only an opaque id and JPEG bytes, never a file name. */
public record ClassifyRequest(Mode mode, List<String> categories, List<Thumb> images) {

    public enum Mode { CATEGORIES, LABELS }

    public record Thumb(String id, byte[] jpeg) {
    }
}
