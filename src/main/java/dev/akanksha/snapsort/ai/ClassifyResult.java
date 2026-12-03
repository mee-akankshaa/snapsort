package dev.akanksha.snapsort.ai;

import java.util.List;

/** One item per requested id, in request order. */
public record ClassifyResult(List<Item> items) {

    /** {@code value} is a folder name (CATEGORIES) or a 1-3 word lowercase label (LABELS). */
    public record Item(String id, String value, double confidence) {
    }
}
