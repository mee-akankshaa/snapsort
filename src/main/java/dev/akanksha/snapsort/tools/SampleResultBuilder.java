package dev.akanksha.snapsort.tools;

import dev.akanksha.snapsort.ai.ClassifyRequest;
import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import dev.akanksha.snapsort.ai.ClassifyRequest.Thumb;
import dev.akanksha.snapsort.ai.GroupResult;
import dev.akanksha.snapsort.ai.ImageClassifier;
import dev.akanksha.snapsort.ai.LabelCount;
import dev.akanksha.snapsort.ai.LabelGrouper;
import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.sort.FolderNames;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Build-time tool, active only under the {@code build-samples} profile: sorts the bundled sample photos
 * once with the real classifier (LABELS mode) and grouper and writes {@code auto-result.json} next to
 * them, so the AI-chosen demo needs no AI call at run time. Run it with GEMINI_API_KEY set.
 */
@Component
@Profile("build-samples")
public class SampleResultBuilder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(SampleResultBuilder.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int THUMB_SIDE = 384;
    private static final int THUMB_MAX_BYTES = 100_000;
    private static final float[] QUALITIES = {0.8f, 0.7f, 0.6f, 0.5f, 0.4f, 0.3f};

    private final ImageClassifier classifier;
    private final LabelGrouper grouper;
    private final SnapSortProperties props;
    private final Duration pause;
    private final Consumer<Duration> sleeper;
    private final Path samplesDir;

    @Autowired
    public SampleResultBuilder(ImageClassifier classifier, LabelGrouper grouper, SnapSortProperties props,
            @Value("${snapsort.samples.pause:PT5S}") Duration pause,
            @Value("${snapsort.samples.dir:src/main/resources/static/samples}") Path samplesDir) {
        this(classifier, grouper, props, pause, SampleResultBuilder::sleep, samplesDir);
    }

    SampleResultBuilder(ImageClassifier classifier, LabelGrouper grouper, SnapSortProperties props, Duration pause) {
        this(classifier, grouper, props, pause, SampleResultBuilder::sleep, null);
    }

    SampleResultBuilder(ImageClassifier classifier, LabelGrouper grouper, SnapSortProperties props, Duration pause,
            Consumer<Duration> sleeper) {
        this(classifier, grouper, props, pause, sleeper, null);
    }

    private SampleResultBuilder(ImageClassifier classifier, LabelGrouper grouper, SnapSortProperties props,
            Duration pause, Consumer<Duration> sleeper, Path samplesDir) {
        this.classifier = classifier;
        this.grouper = grouper;
        this.props = props;
        this.pause = pause;
        this.sleeper = sleeper;
        this.samplesDir = samplesDir;
    }

    @Override
    public void run(String... args) throws Exception {
        build(samplesDir);
    }

    /** Reads manifest.json in {@code dir}, classifies and groups every listed photo, writes auto-result.json. */
    public void build(Path dir) throws IOException {
        List<String> files = new ArrayList<>();
        for (JsonNode n : JSON.readTree(Files.readString(dir.resolve("manifest.json")))) {
            files.add(n.path("file").asString());
        }
        int batch = Math.min(props.maxImagesPerRequest(), 12);
        Map<String, String> labelOf = new LinkedHashMap<>(); // file -> label
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int from = 0; from < files.size(); from += batch) {
            if (from > 0) {
                sleeper.accept(pause);
            }
            List<String> part = files.subList(from, Math.min(files.size(), from + batch));
            List<Thumb> thumbs = new ArrayList<>();
            for (int i = 0; i < part.size(); i++) {
                thumbs.add(new Thumb("i" + i, thumbnail(dir.resolve(part.get(i)))));
            }
            log.info("Classifying photos {}-{} of {}", from + 1, from + part.size(), files.size());
            var res = classifier.classify(new ClassifyRequest(Mode.LABELS, List.of(), thumbs));
            for (int i = 0; i < part.size(); i++) {
                String id = "i" + i;
                String label = res.items().stream().filter(it -> it.id().equals(id)).findFirst()
                        .map(it -> it.value()).orElse("other");
                labelOf.put(part.get(i), label);
                counts.merge(label, 1, Integer::sum);
            }
        }
        sleeper.accept(pause);
        GroupResult grouped = grouper.group(counts.entrySet().stream()
                .map(e -> new LabelCount(e.getKey(), e.getValue())).toList());

        List<Map<String, String>> items = new ArrayList<>();
        List<String> folders = new ArrayList<>(grouped.folders());
        for (String file : files) {
            String folder = FolderNames.clean(grouped.labelToFolder().getOrDefault(labelOf.get(file), FolderNames.OTHER));
            items.add(Map.of("name", file, "folder", folder));
            if (!folders.contains(folder)) {
                folders.add(folder);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("folders", folders);
        out.put("items", items);
        Files.writeString(dir.resolve("auto-result.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out) + "\n");
        log.info("Wrote auto-result.json: {} photos in {} folders", items.size(), folders.size());
    }

    /** Longest side 384 px, JPEG of at most 100 KB. */
    static byte[] thumbnail(Path file) throws IOException {
        BufferedImage src = ImageIO.read(file.toFile());
        if (src == null) {
            throw new IOException("Not a readable image: " + file.getFileName());
        }
        double scale = (double) THUMB_SIDE / Math.max(src.getWidth(), src.getHeight());
        int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        // Step down in halves for a cleaner downscale of large photos.
        BufferedImage cur = src;
        while (cur.getWidth() / 2 > w && cur.getHeight() / 2 > h) {
            BufferedImage half = new BufferedImage(cur.getWidth() / 2, cur.getHeight() / 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D hg = half.createGraphics();
            hg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            hg.drawImage(cur, 0, 0, half.getWidth(), half.getHeight(), null);
            hg.dispose();
            cur = half;
        }
        g.drawImage(cur, 0, 0, w, h, null);
        g.dispose();
        byte[] last = null;
        for (float q : QUALITIES) {
            last = encode(out, q);
            if (last.length <= THUMB_MAX_BYTES) {
                return last;
            }
        }
        throw new IOException("Thumbnail still over 100 KB: " + file.getFileName());
    }

    private static byte[] encode(BufferedImage img, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(quality);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
