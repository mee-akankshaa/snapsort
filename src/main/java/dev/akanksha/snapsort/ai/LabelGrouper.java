package dev.akanksha.snapsort.ai;

import dev.akanksha.snapsort.sort.FolderNames;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Turns distinct image labels (with counts) into 3-8 folders plus a label-to-folder map using one
 * text-only call (one retry on unparseable output). Fewer than three labels skip the call.
 */
@Service
public class LabelGrouper {

    private static final Logger log = LoggerFactory.getLogger(LabelGrouper.class);
    static final int MAX_FOLDERS = 8;
    private static final int MIN_LABELS_FOR_AI = 3;

    private final ObjectProvider<ChatModel> modelProvider;
    private final ChatClient fixedClient;
    private volatile ChatClient lazyClient;

    @Autowired
    public LabelGrouper(ObjectProvider<ChatModel> modelProvider) {
        this.modelProvider = modelProvider;
        this.fixedClient = null;
    }

    /** For tests: use a ready-made client. */
    LabelGrouper(ChatClient client) {
        this.modelProvider = null;
        this.fixedClient = client;
    }

    public GroupResult group(List<LabelCount> labels) {
        List<LabelCount> input = labels == null ? List.of() : labels;
        if (input.isEmpty()) {
            return new GroupResult(List.of(), Map.of());
        }
        if (input.size() < MIN_LABELS_FOR_AI) {
            return oneFolderPerLabel(input, input.size());
        }
        ChatClient client = client();
        for (int attempt = 1; attempt <= 2; attempt++) {
            String content = client.prompt()
                    .system(Prompts.groupSystem())
                    .user(Prompts.groupUser(input))
                    .call()
                    .content();
            JsonNode root = ModelJson.parse(content);
            if (root != null && root.isObject() && root.path("folders").isArray()) {
                GroupResult result = fromModel(input, root);
                if (result != null) {
                    return result;
                }
            }
            log.warn("Model returned unusable grouping (attempt {})", attempt);
        }
        return oneFolderPerLabel(input, MAX_FOLDERS);
    }

    /** Returns null when the reply yields fewer than min(3, distinct labels) non-empty folders. */
    private static GroupResult fromModel(List<LabelCount> input, JsonNode root) {
        List<String> modelFolders = new ArrayList<>();
        for (JsonNode f : root.path("folders")) {
            modelFolders.add(f.asString(""));
        }
        List<String> folders = FolderNames.cleanAll(modelFolders);

        // Model mapping, keyed case-insensitively; values resolved to a known folder or Other.
        Map<String, String> modelMap = new HashMap<>();
        JsonNode mapping = root.path("mapping");
        if (mapping.isObject()) {
            mapping.properties().forEach(e -> modelMap.putIfAbsent(key(e.getKey()), e.getValue().asString("")));
        }
        Map<String, String> byLower = new HashMap<>();
        folders.forEach(f -> byLower.put(f.toLowerCase(Locale.ROOT), f));

        Map<String, String> assigned = new LinkedHashMap<>();
        Map<String, Integer> weight = new LinkedHashMap<>();
        folders.forEach(f -> weight.put(f, 0));
        for (LabelCount lc : input) {
            String target = FolderNames.OTHER;
            String wanted = modelMap.get(key(lc.label()));
            if (wanted != null) {
                String known = byLower.get(FolderNames.clean(wanted).toLowerCase(Locale.ROOT));
                if (known != null) {
                    target = known;
                }
            }
            assigned.put(lc.label(), target);
            weight.merge(target, Math.max(1, lc.count()), Integer::sum);
        }
        weight.remove(FolderNames.OTHER);
        weight.values().removeIf(w -> w == 0);
        long distinct = input.stream().map(l -> FolderNames.clean(l.label()).toLowerCase(Locale.ROOT)).distinct().count();
        if (weight.size() < Math.min(MIN_LABELS_FOR_AI, distinct)) {
            return null;
        }

        // Keep the 8 largest by summed counts; stable sort keeps first appearance on ties.
        List<String> kept = new ArrayList<>(weight.keySet());
        kept.sort((a, b) -> Integer.compare(weight.get(b), weight.get(a)));
        if (kept.size() > MAX_FOLDERS) {
            kept = new ArrayList<>(kept.subList(0, MAX_FOLDERS));
        }
        final List<String> keptFolders = kept;
        assigned.replaceAll((label, f) -> keptFolders.contains(f) ? f : FolderNames.OTHER);
        return new GroupResult(List.copyOf(keptFolders), assigned);
    }

    /** Each of the top {@code limit} labels (by count, ties by first appearance) is its own folder; the rest are Other. */
    private static GroupResult oneFolderPerLabel(List<LabelCount> input, int limit) {
        List<LabelCount> sorted = new ArrayList<>(input);
        sorted.sort((a, b) -> Integer.compare(b.count(), a.count()));
        Map<String, String> chosen = new HashMap<>();
        List<String> folders = new ArrayList<>();
        for (LabelCount lc : sorted) {
            if (folders.size() >= limit) {
                break;
            }
            String name = FolderNames.clean(lc.label());
            if (FolderNames.OTHER.equals(name)) {
                continue;
            }
            String existing = folders.stream().filter(f -> f.equalsIgnoreCase(name)).findFirst().orElse(null);
            if (existing == null) {
                folders.add(name);
                existing = name;
            }
            chosen.put(lc.label(), existing);
        }
        Map<String, String> mapping = new LinkedHashMap<>();
        for (LabelCount lc : input) {
            mapping.put(lc.label(), chosen.getOrDefault(lc.label(), FolderNames.OTHER));
        }
        return new GroupResult(List.copyOf(folders), mapping);
    }

    private static String key(String label) {
        return label == null ? "" : label.strip().toLowerCase(Locale.ROOT);
    }

    /** Throws {@link AiNotConfiguredException} when no key is set; lets callers check before charging limits. */
    public void ensureConfigured() {
        client();
    }

    private ChatClient client() {
        if (fixedClient != null) {
            return fixedClient;
        }
        ChatClient c = lazyClient;
        if (c == null) {
            ChatModel model = modelProvider.getIfAvailable();
            if (model == null) {
                throw new AiNotConfiguredException();
            }
            c = ChatClient.create(model);
            lazyClient = c;
        }
        return c;
    }
}
