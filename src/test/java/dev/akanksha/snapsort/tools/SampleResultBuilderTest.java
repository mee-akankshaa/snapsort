package dev.akanksha.snapsort.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.akanksha.snapsort.ai.ClassifyRequest;
import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import dev.akanksha.snapsort.ai.ClassifyResult;
import dev.akanksha.snapsort.ai.ClassifyResult.Item;
import dev.akanksha.snapsort.ai.GroupResult;
import dev.akanksha.snapsort.ai.ImageClassifier;
import dev.akanksha.snapsort.ai.LabelCount;
import dev.akanksha.snapsort.ai.LabelGrouper;
import dev.akanksha.snapsort.config.SnapSortProperties;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SampleResultBuilderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path dir;

    private List<String> writeSamples(int n) throws Exception {
        List<String> files = new ArrayList<>();
        List<Map<String, String>> manifest = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String name = "photo-" + i + ".jpg";
            BufferedImage img = new BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new Color(i * 6 % 256, 80, 160));
            g.fillRect(0, 0, 800, 600);
            g.dispose();
            ImageIO.write(img, "jpg", dir.resolve(name).toFile());
            files.add(name);
            manifest.add(Map.of("file", name, "credit", "Someone", "source", "https://example.org/" + i, "license", "CC0"));
        }
        Files.writeString(dir.resolve("manifest.json"), JSON.writeValueAsString(manifest));
        return files;
    }

    @Test
    void builderWritesEveryManifestFileExactlyOnce() throws Exception {
        List<String> files = writeSamples(30);
        ImageClassifier classifier = mock(ImageClassifier.class);
        LabelGrouper grouper = mock(LabelGrouper.class);
        when(classifier.classify(any())).thenAnswer(inv -> {
            ClassifyRequest req = inv.getArgument(0);
            return new ClassifyResult(req.images().stream()
                    .map(t -> new Item(t.id(), Integer.parseInt(t.id().substring(1)) % 2 == 0 ? "tabby cat" : "pizza slice", 1.0))
                    .toList());
        });
        when(grouper.group(any())).thenReturn(new GroupResult(List.of("Pets", "Food"),
                Map.of("tabby cat", "Pets", "pizza slice", "Food")));

        SampleResultBuilder builder = new SampleResultBuilder(classifier, grouper,
                new SnapSortProperties(null, 12, 300, 10, 450, 0.5, 40), Duration.ZERO);
        builder.build(dir);

        // 30 images -> batches of 12, 12, 6; labels mode; thumbnails small; ids opaque
        ArgumentCaptor<ClassifyRequest> reqs = ArgumentCaptor.forClass(ClassifyRequest.class);
        verify(classifier, times(3)).classify(reqs.capture());
        assertThat(reqs.getAllValues()).extracting(r -> r.images().size()).containsExactly(12, 12, 6);
        for (ClassifyRequest r : reqs.getAllValues()) {
            assertThat(r.mode()).isEqualTo(Mode.LABELS);
            for (ClassifyRequest.Thumb t : r.images()) {
                assertThat(t.id()).matches("i\\d+");
                assertThat(t.jpeg().length).isLessThanOrEqualTo(100_000);
                BufferedImage th = ImageIO.read(new ByteArrayInputStream(t.jpeg()));
                assertThat(Math.max(th.getWidth(), th.getHeight())).isEqualTo(384);
            }
        }
        ArgumentCaptor<List<LabelCount>> counts = ArgumentCaptor.forClass(List.class);
        verify(grouper).group(counts.capture());
        assertThat(counts.getValue()).containsExactlyInAnyOrder(new LabelCount("tabby cat", 15), new LabelCount("pizza slice", 15));

        JsonNode out = JSON.readTree(Files.readString(dir.resolve("auto-result.json")));
        assertThat(out.path("folders").valueStream().map(JsonNode::asString).toList()).containsExactly("Pets", "Food");
        List<String> names = out.path("items").valueStream().map(n -> n.path("name").asString()).toList();
        assertThat(names).containsExactlyInAnyOrderElementsOf(files).doesNotHaveDuplicates();
        assertThat(out.path("items").valueStream().map(n -> n.path("folder").asString()).distinct().toList())
                .containsExactlyInAnyOrder("Pets", "Food");
        assertThat(out.path("items").get(0).has("thumbUrl")).isFalse();
    }

    @Test
    void pausesBetweenEveryAiCall() throws Exception {
        writeSamples(25);
        ImageClassifier classifier = mock(ImageClassifier.class);
        LabelGrouper grouper = mock(LabelGrouper.class);
        when(classifier.classify(any())).thenAnswer(inv -> new ClassifyResult(((ClassifyRequest) inv.getArgument(0)).images()
                .stream().map(t -> new Item(t.id(), "x", 1.0)).toList()));
        when(grouper.group(any())).thenReturn(new GroupResult(List.of(), Map.of("x", "Other")));
        List<Duration> naps = new ArrayList<>();
        SampleResultBuilder builder = new SampleResultBuilder(classifier, grouper,
                new SnapSortProperties(null, 12, 300, 10, 450, 0.5, 40), Duration.ofSeconds(5), naps::add);
        builder.build(dir);
        assertThat(naps).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5)); // 3 classify calls + 1 group call
    }
}
