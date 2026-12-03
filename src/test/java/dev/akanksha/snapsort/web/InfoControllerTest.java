package dev.akanksha.snapsort.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import dev.akanksha.snapsort.config.SnapSortProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

@EnableConfigurationProperties(SnapSortProperties.class)
@WebMvcTest(value = InfoController.class, properties = "spring.ai.google.genai.api-key=")
class InfoControllerTest {

    @Autowired
    MockMvc mvc;

    @Test
    void infoReportsLimitsAndWhetherAiIsConfigured() throws Exception {
        mvc.perform(get("/api/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.model").value("gemini-flash-lite-latest"))
                .andExpect(jsonPath("$.maxImagesPerRequest").value(12))
                .andExpect(jsonPath("$.visitorDailyImages").value(300))
                .andExpect(jsonPath("$.aiConfigured").value(false));
    }
}

@EnableConfigurationProperties(SnapSortProperties.class)
@WebMvcTest(value = InfoController.class, properties = "spring.ai.google.genai.api-key=secret-test-value")
class InfoControllerWithKeyTest {

    @Autowired
    MockMvc mvc;

    @Test
    void reportsConfiguredButNeverRevealsKey() throws Exception {
        mvc.perform(get("/api/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiConfigured").value(true))
                .andExpect(content().string(not(containsString("secret-test-value"))));
    }
}
