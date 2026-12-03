package dev.akanksha.snapsort;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.ai.google.genai.api-key=fake-key-for-wiring-test")
class GeminiWiringTest {

    @Autowired
    ObjectProvider<ChatModel> chatModel;

    @Test
    void chatModelIsWiredWhenKeyIsPresent() {
        assertThat(chatModel.getIfAvailable()).isNotNull();
    }
}

@SpringBootTest(properties = "spring.ai.google.genai.api-key=")
class GeminiNoKeyWiringTest {

    @Autowired
    ObjectProvider<ChatModel> chatModel;

    @Test
    void noChatModelWithoutKey() {
        assertThat(chatModel.getIfAvailable()).isNull();
    }
}

@SpringBootTest(properties = "spring.ai.google.genai.api-key=fake-key-for-wiring-test")
class ClassifierWiringTest {

    @Autowired
    ObjectProvider<org.springframework.ai.chat.client.ChatClient.Builder> builder;

    @Autowired
    dev.akanksha.snapsort.ai.ImageClassifier classifier;

    @Test
    void chatClientBuilderAvailableWhenKeyPresent() {
        assertThat(builder.getIfAvailable()).isNotNull();
        assertThat(classifier).isNotNull();
    }
}

@SpringBootTest(properties = "spring.ai.google.genai.api-key=")
class ClassifierNoKeyWiringTest {

    @Autowired
    dev.akanksha.snapsort.ai.ImageClassifier classifier;

    @Test
    void appBootsAndClassifyFailsClearlyWithoutKey() {
        var req = new dev.akanksha.snapsort.ai.ClassifyRequest(
                dev.akanksha.snapsort.ai.ClassifyRequest.Mode.LABELS, java.util.List.of(),
                java.util.List.of(new dev.akanksha.snapsort.ai.ClassifyRequest.Thumb("i0", new byte[] {1})));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> classifier.classify(req))
                .isInstanceOf(dev.akanksha.snapsort.ai.AiNotConfiguredException.class);
    }
}
