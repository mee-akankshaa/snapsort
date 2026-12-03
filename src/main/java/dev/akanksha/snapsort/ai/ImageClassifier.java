package dev.akanksha.snapsort.ai;

import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import dev.akanksha.snapsort.ai.ClassifyRequest.Thumb;
import dev.akanksha.snapsort.ai.ClassifyResult.Item;
import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.sort.FolderNames;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;
import tools.jackson.databind.JsonNode;

/**
 * Classifies one batch of thumbnails with a single vision call (one retry on unparseable output).
 * The bean always exists so the app boots without a key; the missing key surfaces as
 * {@link AiNotConfiguredException} when classify is called.
 */
@Service
public class ImageClassifier {

    private static final Logger log = LoggerFactory.getLogger(ImageClassifier.class);
    private static final int MAX_LABEL_CHARS = 60;
    private static final int MAX_LABEL_WORDS = 3;

    private final ObjectProvider<ChatModel> modelProvider;
    private final ChatClient fixedClient;
    private final SnapSortProperties props;
    private volatile ChatClient lazyClient;

    @Autowired
    public ImageClassifier(ObjectProvider<ChatModel> modelProvider, SnapSortProperties props) {
        this.modelProvider = modelProvider;
        this.fixedClient = null;
        this.props = props;
    }

    /** For tests: use a ready-made client. */
    ImageClassifier(ChatClient client, SnapSortProperties props) {
        this.modelProvider = null;
        this.fixedClient = client;
        this.props = props;
    }

    public ClassifyResult classify(ClassifyRequest req) {
        List<Thumb> images = req.images();
        if (images == null || images.isEmpty()) {
            return new ClassifyResult(List.of());
        }
        if (images.size() > props.maxImagesPerRequest()) {
            throw new IllegalArgumentException(
                    "At most " + props.maxImagesPerRequest() + " images per request");
        }
        ChatClient client = client();
        List<String> ids = images.stream().map(Thumb::id).toList();
        List<String> allowed = new ArrayList<>(FolderNames.cleanAll(req.categories()));
        allowed.add(FolderNames.OTHER);

        for (int attempt = 1; attempt <= 2; attempt++) {
            String raw = call(client, req.mode(), allowed, images, ids);
            JsonNode array = parseArray(raw);
            if (array != null) {
                return new ClassifyResult(repair(req.mode(), allowed, ids, array));
            }
            log.warn("Model returned unparseable output (attempt {})", attempt);
        }
        return new ClassifyResult(ids.stream().map(id -> fallback(req.mode(), id)).toList());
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

    private String call(ChatClient client, Mode mode, List<String> allowed, List<Thumb> images, List<String> ids) {
        String content = client.prompt()
                .system(Prompts.system(mode, allowed))
                .user(u -> {
                    u.text(Prompts.user(ids));
                    for (Thumb t : images) {
                        u.media(MimeTypeUtils.IMAGE_JPEG, new ByteArrayResource(t.jpeg()));
                    }
                })
                .call()
                .content();
        return content == null ? "" : content;
    }

    /** Returns the JSON array, or null when the text is not a parseable array. */
    private static JsonNode parseArray(String raw) {
        JsonNode node = ModelJson.parse(raw);
        return node != null && node.isArray() ? node : null;
    }

    private List<Item> repair(Mode mode, List<String> allowed, List<String> ids, JsonNode array) {
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode n : array) {
            String id = n.path("id").asString("");
            byId.putIfAbsent(id, n);
        }
        List<Item> items = new ArrayList<>(ids.size());
        for (String id : ids) {
            JsonNode n = byId.get(id);
            items.add(n == null ? fallback(mode, id) : mode == Mode.CATEGORIES
                    ? categoryItem(id, n, allowed) : labelItem(id, n));
        }
        return items;
    }

    private Item categoryItem(String id, JsonNode n, List<String> allowed) {
        double raw = n.path("confidence").asDouble(0.0);
        double confidence = Double.isFinite(raw) ? Math.max(0.0, Math.min(1.0, raw)) : 0.0;
        String cleaned = FolderNames.clean(n.path("category").asString(""));
        String match = allowed.stream()
                .filter(a -> a.equalsIgnoreCase(cleaned)).findFirst().orElse(FolderNames.OTHER);
        if (confidence < props.minConfidence()) {
            match = FolderNames.OTHER;
        }
        return new Item(id, match, confidence);
    }

    private static Item labelItem(String id, JsonNode n) {
        String label = cleanLabel(n.path("label").asString(""));
        return label.isEmpty() ? fallback(Mode.LABELS, id) : new Item(id, label, 1.0);
    }

    /** The label rule: forbidden chars out, lowercase, at most MAX_LABEL_WORDS words and 60 chars. Empty if nothing is left. */
    public static String cleanLabel(String raw) {
        String[] words = FolderNames.sanitize(raw == null ? "" : raw).toLowerCase(Locale.ROOT).split(" ");
        List<String> kept = new ArrayList<>();
        for (String w : words) {
            String word = w.replaceAll("^\\.+|\\.+$", "");
            if (!word.isEmpty() && kept.size() < MAX_LABEL_WORDS) {
                kept.add(word);
            }
        }
        String joined = String.join(" ", kept);
        if (joined.length() > MAX_LABEL_CHARS) {
            joined = joined.substring(0, MAX_LABEL_CHARS).strip();
        }
        return joined;
    }

    private static Item fallback(Mode mode, String id) {
        return new Item(id, mode == Mode.CATEGORIES ? FolderNames.OTHER : "other", 0.0);
    }
}
