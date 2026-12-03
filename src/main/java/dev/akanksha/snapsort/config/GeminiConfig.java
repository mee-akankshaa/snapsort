package dev.akanksha.snapsort.config;

import org.springframework.ai.model.google.genai.autoconfigure.chat.GoogleGenAiChatAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Spring AI's Google GenAI auto-configuration throws at startup when no API key is set. The app must
 * boot (and pass tests) without a key, so the auto-configuration is excluded in application.properties
 * and only imported here when the key is non-blank.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("!'${spring.ai.google.genai.api-key:}'.isBlank()")
@Import(GoogleGenAiChatAutoConfiguration.class)
class GeminiConfig {
}
