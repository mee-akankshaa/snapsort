package dev.akanksha.snapsort.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import dev.akanksha.snapsort.ai.ClassifyRequest.Thumb;
import dev.akanksha.snapsort.config.SnapSortProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

class ImageClassifierTest {

    private static final SnapSortProperties PROPS = new SnapSortProperties(null, 12, 300, 10, 450, 0.5, 40);

    private final ChatModel chatModel = mock(ChatModel.class);
    private final ImageClassifier classifier;

    ImageClassifierTest() {
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        classifier = new ImageClassifier(ChatClient.create(chatModel), PROPS);
    }

    private static ChatResponse reply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private void replies(String first, String... more) {
        var stub = when(chatModel.call(any(Prompt.class))).thenReturn(reply(first));
        for (String m : more) {
            stub = stub.thenReturn(reply(m));
        }
    }

    private static List<Thumb> thumbs(int n) {
        return IntStream.range(0, n).mapToObj(i -> new Thumb("i" + i, new byte[] {(byte) i, 1, 2})).toList();
    }

    private static ClassifyRequest categories(int n, String... cats) {
        return new ClassifyRequest(Mode.CATEGORIES, List.of(cats), thumbs(n));
    }

    @Test
    void categoriesModeMapsEveryIdToAnAllowedCategory() {
        replies("""
                [{"id":"i1","category":"pets","confidence":0.9},
                 {"id":"i0","category":"Food","confidence":0.8},
                 {"id":"i2","category":"Other","confidence":0.7}]""");
        ClassifyResult r = classifier.classify(categories(3, "Food", "Pets"));
        assertThat(r.items()).extracting(ClassifyResult.Item::id).containsExactly("i0", "i1", "i2");
        assertThat(r.items()).extracting(ClassifyResult.Item::value).containsExactly("Food", "Pets", "Other");
    }

    @Test
    void lowConfidenceBecomesOther() {
        replies("[{\"id\":\"i0\",\"category\":\"Food\",\"confidence\":0.3}]");
        ClassifyResult r = classifier.classify(categories(1, "Food"));
        assertThat(r.items().get(0).value()).isEqualTo("Other");
    }

    @Test
    void unknownCategoryBecomesOther() {
        replies("[{\"id\":\"i0\",\"category\":\"Spaceships\",\"confidence\":0.99}]");
        ClassifyResult r = classifier.classify(categories(1, "Food"));
        assertThat(r.items().get(0).value()).isEqualTo("Other");
    }

    @Test
    void malformedJsonIsRetriedOnceThenSucceeds() {
        replies("not json", "[{\"id\":\"i0\",\"category\":\"Food\",\"confidence\":0.9}]");
        ClassifyResult r = classifier.classify(categories(1, "Food"));
        assertThat(r.items().get(0).value()).isEqualTo("Food");
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void malformedJsonTwiceFallsBackToOtherWithoutException() {
        replies("not json", "{still: bad");
        ClassifyResult r = classifier.classify(categories(2, "Food"));
        assertThat(r.items()).extracting(ClassifyResult.Item::id).containsExactly("i0", "i1");
        assertThat(r.items()).allSatisfy(it -> {
            assertThat(it.value()).isEqualTo("Other");
            assertThat(it.confidence()).isZero();
        });
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void fencedJsonIsAccepted() {
        replies("```json\n[{\"id\":\"i0\",\"category\":\"Food\",\"confidence\":0.9}]\n```");
        assertThat(classifier.classify(categories(1, "Food")).items().get(0).value()).isEqualTo("Food");
        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    @Test
    void missingAndDuplicateIdsAreRepaired() {
        replies("""
                [{"id":"i0","category":"Food","confidence":0.9},
                 {"id":"i1","category":"Pets","confidence":0.9},
                 {"id":"i1","category":"Food","confidence":0.9}]""");
        ClassifyResult r = classifier.classify(categories(3, "Food", "Pets"));
        assertThat(r.items()).extracting(ClassifyResult.Item::id).containsExactly("i0", "i1", "i2");
        assertThat(r.items()).extracting(ClassifyResult.Item::value).containsExactly("Food", "Pets", "Other");
    }

    @Test
    void labelsModeLowercasesAndTrimsToThreeWords() {
        replies("[{\"id\":\"i0\",\"label\":\"  Golden Retriever Dog Playing \"}]");
        ClassifyResult r = classifier.classify(new ClassifyRequest(Mode.LABELS, List.of(), thumbs(1)));
        assertThat(r.items().get(0).value()).isEqualTo("golden retriever dog");
        assertThat(r.items().get(0).confidence()).isEqualTo(1.0);
    }

    @Test
    void labelsAreSanitisedForFolderUse() {
        replies("""
                [{"id":"i0","label":"../../x"},{"id":"i1","label":"a/b"},
                 {"id":"i2","label":"con:"},{"id":"i3","label":".."}]""");
        ClassifyResult r = classifier.classify(new ClassifyRequest(Mode.LABELS, List.of(), thumbs(4)));
        assertThat(r.items()).extracting(ClassifyResult.Item::value).containsExactly("x", "a b", "con", "other");
        assertThat(r.items().get(3).confidence()).isZero();
    }

    @Test
    void nanConfidenceBecomesOther() {
        replies("[{\"id\":\"i0\",\"category\":\"Food\",\"confidence\":\"NaN\"}]");
        ClassifyResult.Item it = classifier.classify(categories(1, "Food")).items().get(0);
        assertThat(it.value()).isEqualTo("Other");
        assertThat(it.confidence()).isZero();
    }

    @Test
    void promptListsOnlyIdsAndNoFileExtensions() {
        replies("[]");
        classifier.classify(categories(5, "Food"));
        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        List<UserMessage> users = new ArrayList<>();
        for (Message m : captor.getValue().getInstructions()) {
            if (m instanceof UserMessage um) {
                users.add(um);
            }
        }
        assertThat(users).hasSize(1);
        String text = users.get(0).getText();
        for (int i = 0; i < 5; i++) {
            assertThat(text).contains("i" + i);
        }
        assertThat(text.toLowerCase()).doesNotContain(".jpg", ".jpeg", ".png");
        var media = users.get(0).getMedia();
        assertThat(media).hasSize(5);
        for (int i = 0; i < 5; i++) {
            byte[] data = (byte[]) media.get(i).getData();
            assertThat(media.get(i).getMimeType().toString()).isEqualTo("image/jpeg");
            assertThat(data[0]).isEqualTo((byte) i); // attached in id order
        }
    }

    @Test
    void rejectsMoreThanMaxImages() {
        assertThatThrownBy(() -> classifier.classify(categories(13, "Food")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failsClearlyWhenAiIsNotConfigured() {
        ImageClassifier unconfigured = new ImageClassifier(
                new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                        .getBeanProvider(ChatModel.class), PROPS);
        assertThatThrownBy(() -> unconfigured.classify(categories(1, "Food")))
                .isInstanceOf(AiNotConfiguredException.class);
    }
}
