package dev.akanksha.snapsort.ai;

import java.util.List;
import java.util.Map;

/** Folder names (never containing "Other") and a map from every input label to a folder or "Other". */
public record GroupResult(List<String> folders, Map<String, String> labelToFolder) {
}
