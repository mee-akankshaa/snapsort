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
