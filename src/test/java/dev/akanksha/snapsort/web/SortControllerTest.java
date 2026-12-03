package dev.akanksha.snapsort.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.genai.errors.ClientException;
import com.google.genai.errors.ServerException;
import dev.akanksha.snapsort.ai.AiNotConfiguredException;
import dev.akanksha.snapsort.ai.ClassifyRequest;
import dev.akanksha.snapsort.ai.ClassifyResult;
import dev.akanksha.snapsort.ai.GroupResult;
import dev.akanksha.snapsort.ai.ImageClassifier;
import dev.akanksha.snapsort.ai.LabelCount;
import dev.akanksha.snapsort.ai.LabelGrouper;
import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException;
import dev.akanksha.snapsort.limits.MutableClock;
import dev.akanksha.snapsort.limits.QuotaGuard;
import dev.akanksha.snapsort.limits.VisitorLimiter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

@EnableConfigurationProperties(SnapSortProperties.class)
@WebMvcTest(value = SortController.class, properties = {"snapsort.visitor-daily-images=20", "snapsort.visitor-daily-requests=3"})
@Import({VisitorLimiter.class, SortControllerTest.TestClock.class})
class SortControllerTest {

    static final String CAP_COPY =
            "Daily demo limit reached. The sample photos still work, or run it locally with your own key.";

    @TestConfiguration
    static class TestClock {
        @Bean
        Clock clock() {
            return new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
        }
    }

    @Autowired MockMvc mvc;
    @MockitoBean ImageClassifier classifier;
    @MockitoBean LabelGrouper grouper;
    @MockitoBean QuotaGuard guard;

    @org.junit.jupiter.api.BeforeEach
    void defaults() {
        given(classifier.classify(any())).willReturn(new ClassifyResult(List.of()));
        given(grouper.group(any())).willReturn(new GroupResult(List.of(), Map.of()));
    }

    private static byte[] jpeg(int size) {
        byte[] b = new byte[size];
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[2] = (byte) 0xFF;
        return b;
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static String image(String id, byte[] bytes) {
        return "{\"id\":\"" + id + "\",\"jpegBase64\":\"" + b64(bytes) + "\"}";
    }

    private static String body(String mode, String categories, String... images) {
        return "{\"mode\":\"" + mode + "\",\"categories\":" + categories + ",\"images\":["
                + String.join(",", images) + "]}";
    }

    private static String images(int n) {
        return IntStream.range(0, n).mapToObj(i -> image("i" + i, jpeg(10))).collect(Collectors.joining(","));
    }

    private org.springframework.test.web.servlet.ResultActions classify(String json, String ip) throws Exception {
        return mvc.perform(post("/api/classify").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", ip).content(json));
    }

    @Test
    void classifyReturnsItemsAndRemaining() throws Exception {
        given(classifier.classify(any())).willReturn(new ClassifyResult(List.of(
                new ClassifyResult.Item("i0", "Pets", 0.9), new ClassifyResult.Item("i1", "Other", 0.2))));

        classify(body("CATEGORIES", "[\"Pets\",\"Food\"]", image("i0", jpeg(10)), image("i1", jpeg(10))), "9.9.9.1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("i0"))
                .andExpect(jsonPath("$.items[0].value").value("Pets"))
                .andExpect(jsonPath("$.items[1].confidence").value(0.2))
                .andExpect(jsonPath("$.remainingToday").value(18));

        ArgumentCaptor<ClassifyRequest> cap = ArgumentCaptor.forClass(ClassifyRequest.class);
        verify(classifier).classify(cap.capture());
        assertThat(cap.getValue().mode()).isEqualTo(ClassifyRequest.Mode.CATEGORIES);
        assertThat(cap.getValue().categories()).containsExactly("Pets", "Food");
        assertThat(cap.getValue().images().get(0).jpeg()).isEqualTo(jpeg(10));
        verify(guard).acquire();
    }

    @Test
    void labelsModeIgnoresCategories() throws Exception {
        given(classifier.classify(any())).willReturn(new ClassifyResult(List.of(
                new ClassifyResult.Item("i0", "dog", 1.0))));
        classify(body("LABELS", "null", image("i0", jpeg(10))), "9.9.9.2").andExpect(status().isOk());
    }

    @Test
    void rejectsThirteenImages() throws Exception {
        classify(body("LABELS", "[]", images(13)), "9.9.9.3").andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(classifier);
    }

    @Test
    void rejectsEmptyImageList() throws Exception {
        classify(body("LABELS", "[]"), "9.9.9.4").andExpect(status().isBadRequest());
    }

    @Test
    void rejectsOversizedThumbnail() throws Exception {
        classify(body("LABELS", "[]", image("i0", jpeg(100 * 1024 + 1))), "9.9.9.5").andExpect(status().isBadRequest());
        classify(body("LABELS", "[]", image("i0", jpeg(100 * 1024))), "9.9.9.5").andExpect(status().isOk());
    }

    @Test
    void rejectsNonJpegBytes() throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};
        classify(body("LABELS", "[]", image("i0", png)), "9.9.9.6").andExpect(status().isBadRequest());
        verifyNoInteractions(classifier);
    }

    @Test
    void rejectsBadBase64BadIdsDuplicateIdsAndMissingCategories() throws Exception {
        classify(body("LABELS", "[]", "{\"id\":\"i0\",\"jpegBase64\":\"!!notbase64!!\"}"), "9.9.9.7")
                .andExpect(status().isBadRequest());
        classify(body("LABELS", "[]", image("photo.jpg", jpeg(10))), "9.9.9.7").andExpect(status().isBadRequest());
        classify(body("LABELS", "[]", image("i0", jpeg(10)), image("i0", jpeg(10))), "9.9.9.7")
                .andExpect(status().isBadRequest());
        classify(body("CATEGORIES", "[]", image("i0", jpeg(10))), "9.9.9.7").andExpect(status().isBadRequest());
        classify(body("CATEGORIES", "[\"///\"]", image("i0", jpeg(10))), "9.9.9.7").andExpect(status().isBadRequest());
        classify("{\"mode\":\"NOPE\",\"images\":[]}", "9.9.9.7").andExpect(status().isBadRequest());
        classify("not json", "9.9.9.7").andExpect(status().isBadRequest());
        verifyNoInteractions(classifier);
    }

    @Test
    void visitorCapReturns429WithKindAndRetryAfter() throws Exception {
        classify(body("LABELS", "[]", images(12)), "9.9.9.8").andExpect(status().isOk());
        classify(body("LABELS", "[]", images(9)), "9.9.9.8")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.kind").value("VISITOR_DAILY"))
                .andExpect(jsonPath("$.detail").value(CAP_COPY));
    }

    @Test
    void retryAfterIsWholeSecondsUntilUtcMidnight() throws Exception {
        classify(body("LABELS", "[]", images(12)), "9.9.9.9");
        classify(body("LABELS", "[]", images(9)), "9.9.9.9")
                .andExpect(header().string("Retry-After", "50400")); // 10:00 -> 24:00
    }

    @Test
    void visitorKeyIsTheLastForwardedEntryElseRemoteAddress() throws Exception {
        classify(body("LABELS", "[]", images(12)), "1.1.1.1, 9.9.2.9").andExpect(status().isOk());
        // rotating the client-supplied first entry does not escape the cap
        classify(body("LABELS", "[]", images(9)), "2.2.2.2, 9.9.2.9").andExpect(status().isTooManyRequests());
        classify(body("LABELS", "[]", images(9)), "1.1.1.1, 9.9.2.8").andExpect(status().isOk());

        // No header: falls back to remote address (127.0.0.1 in MockMvc)
        mvc.perform(post("/api/classify").contentType(MediaType.APPLICATION_JSON)
                .content(body("LABELS", "[]", images(12)))).andExpect(status().isOk());
        mvc.perform(post("/api/classify").contentType(MediaType.APPLICATION_JSON)
                .content(body("LABELS", "[]", images(9)))).andExpect(status().isTooManyRequests());
    }

    @Test
    void visitorDailyRequestCapCoversGroupCalls() throws Exception {
        String json = "{\"labels\":[{\"label\":\"dog\",\"count\":3}]}";
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Forwarded-For", "9.9.4.1").content(json)).andExpect(status().isOk());
        }
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.4.1").content(json))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.kind").value("VISITOR_DAILY"))
                .andExpect(jsonPath("$.detail").value(CAP_COPY));
    }

    @Test
    void noKeyDoesNotChargeTheVisitor() throws Exception {
        org.mockito.Mockito.doThrow(new AiNotConfiguredException()).when(classifier).ensureConfigured();
        org.mockito.Mockito.doThrow(new AiNotConfiguredException()).when(grouper).ensureConfigured();
        classify(body("LABELS", "[]", images(5)), "9.9.3.1").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("AI not configured"));
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.3.1").content("{\"labels\":[{\"label\":\"dog\",\"count\":3}]}"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/limits").header("X-Forwarded-For", "9.9.3.1"))
                .andExpect(jsonPath("$.remainingToday").value(20));
        verifyNoInteractions(guard);
        verify(classifier, org.mockito.Mockito.never()).classify(any());
    }

    @Test
    void noKeyReturns503() throws Exception {
        given(classifier.classify(any())).willThrow(new AiNotConfiguredException());
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.8.1")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("AI not configured"));
    }

    @Test
    void geminiQuotaErrorTriggersBackOffAnd429() throws Exception {
        given(classifier.classify(any())).willThrow(new ClientException(429, "RESOURCE_EXHAUSTED",
                "Quota exceeded {\"retryDelay\":\"82759s\"}"));
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.8.2")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.kind").value("GLOBAL_DAILY"))
                .andExpect(header().string("Retry-After", "82759"))
                .andExpect(content().string(not(containsString("RESOURCE_EXHAUSTED"))));
        verify(guard).backOff(Duration.ofSeconds(82759));
    }

    @Test
    void globalGuardRefusalIs429GlobalDaily() throws Exception {
        org.mockito.Mockito.doThrow(new LimitExceededException(LimitExceededException.Kind.GLOBAL_DAILY,
                Duration.ofHours(3))).when(guard).acquire();
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.8.3")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.kind").value("GLOBAL_DAILY"))
                .andExpect(header().string("Retry-After", "10800"));
        verify(classifier, org.mockito.Mockito.never()).classify(any());
    }

    @Test
    void otherModelErrorsAre502WithoutEchoingTheMessage() throws Exception {
        given(classifier.classify(any())).willThrow(new ServerException(500, "INTERNAL", "secret upstream detail"));
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.8.4")
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail").value("AI service unavailable, try again"))
                .andExpect(content().string(not(containsString("secret upstream detail"))));

        org.mockito.Mockito.doThrow(new IllegalStateException("kaboom network")).when(classifier).classify(any());
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.8.4")
                .andExpect(status().isBadGateway())
                .andExpect(content().string(not(containsString("kaboom"))));
    }

    @Test
    void errorsNeverEchoImageData() throws Exception {
        byte[] bytes = jpeg(2000);
        Arrays.fill(bytes, 3, bytes.length, (byte) 'Q');
        String b64 = b64(bytes);
        // 400 (too many), 429, 502 and 503 bodies must not contain the base64 payload
        String tooMany = body("LABELS", "[]", IntStream.range(0, 13)
                .mapToObj(i -> image("i" + i, bytes)).toArray(String[]::new));
        classify(tooMany, "9.9.7.1").andExpect(content().string(not(containsString(b64.substring(8, 60)))));

        given(classifier.classify(any())).willThrow(new IllegalStateException(b64));
        classify(body("LABELS", "[]", image("i0", bytes)), "9.9.7.2")
                .andExpect(status().isBadGateway())
                .andExpect(content().string(not(containsString(b64.substring(8, 60)))));
        classify(body("LABELS", "[]", image("i0", new byte[]{1, 2, 3, 4})), "9.9.7.3")
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("AQIDBA"))));
    }

    @Test
    void groupReturnsFoldersAndMapping() throws Exception {
        given(grouper.group(any())).willReturn(new GroupResult(List.of("Animals"), Map.of("dog", "Animals")));
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.6.1")
                        .content("{\"labels\":[{\"label\":\"dog\",\"count\":3}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folders[0]").value("Animals"))
                .andExpect(jsonPath("$.labelToFolder.dog").value("Animals"));
        ArgumentCaptor<List<LabelCount>> cap = ArgumentCaptor.forClass(List.class);
        verify(grouper).group(cap.capture());
        assertThat(cap.getValue()).containsExactly(new LabelCount("dog", 3));
        verify(guard).acquire();
    }

    @Test
    void groupDoesNotChargeImagesAndRejectsEmptyLabels() throws Exception {
        given(grouper.group(any())).willReturn(new GroupResult(List.of(), Map.of()));
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", "9.9.6.2").content("{\"labels\":[{\"label\":\"dog\",\"count\":3}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/limits").header("X-Forwarded-For", "9.9.6.2"))
                .andExpect(jsonPath("$.remainingToday").value(20));
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", "9.9.6.2").content("{\"labels\":[]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void limitsEndpointReportsRemaining() throws Exception {
        mvc.perform(get("/api/limits").header("X-Forwarded-For", "9.9.5.1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.remainingToday").value(20));
    }

    @Test
    void chunkedBodyOverTwoMbIs413() throws Exception {
        byte[] pad = new byte[2 * 1024 * 1024 + 10];
        Arrays.fill(pad, (byte) 'a');
        String json = "{\"mode\":\"LABELS\",\"pad\":\"" + new String(pad, StandardCharsets.US_ASCII) + "\"}";
        RequestBuilder chunked = ctx -> {
            MockHttpServletRequest r = new MockHttpServletRequest(ctx, "POST", "/api/classify") {
                @Override
                public long getContentLengthLong() {
                    return -1; // as if Transfer-Encoding: chunked
                }
            };
            r.setContentType(MediaType.APPLICATION_JSON_VALUE);
            r.setContent(json.getBytes(StandardCharsets.UTF_8));
            return r;
        };
        mvc.perform(chunked).andExpect(status().isPayloadTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(413));
    }

    @Test
    void moreThanTwentyCategoriesIs400() throws Exception {
        String cats = IntStream.range(0, 21).mapToObj(i -> "\"Cat" + i + "\"").collect(Collectors.joining(",", "[", "]"));
        classify(body("CATEGORIES", cats, image("i0", jpeg(10))), "9.9.20.1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Use at most 20 categories"));
        verifyNoInteractions(classifier);
    }

    @Test
    void twentyCategoriesAreAccepted() throws Exception {
        String cats = IntStream.range(0, 20).mapToObj(i -> "\"Cat" + i + "\"").collect(Collectors.joining(",", "[", "]"));
        classify(body("CATEGORIES", cats, image("i0", jpeg(10))), "9.9.20.2").andExpect(status().isOk());
    }

    @Test
    void longCategoryIsCutToFortyChars() throws Exception {
        classify(body("CATEGORIES", "[\"" + "a".repeat(200) + "\"]", image("i0", jpeg(10))), "9.9.20.3")
                .andExpect(status().isOk());
        ArgumentCaptor<ClassifyRequest> cap = ArgumentCaptor.forClass(ClassifyRequest.class);
        verify(classifier).classify(cap.capture());
        assertThat(cap.getValue().categories().get(0)).hasSize(40);
    }

    @Test
    void groupWithMoreThanThreeHundredLabelsIs400() throws Exception {
        String labels = IntStream.range(0, 301).mapToObj(i -> "{\"label\":\"l" + i + "\",\"count\":1}")
                .collect(Collectors.joining(",", "{\"labels\":[", "]}"));
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.20.4").content(labels))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(grouper);
    }

    @Test
    void groupLabelsAreSanitisedAndCutToSixtyChars() throws Exception {
        String json = "{\"labels\":[{\"label\":\"" + "a".repeat(200) + "\",\"count\":2},"
                + "{\"label\":\"do/g:\\\\ x\",\"count\":1}]}";
        mvc.perform(post("/api/group").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.20.5").content(json))
                .andExpect(status().isOk());
        ArgumentCaptor<List<LabelCount>> cap = ArgumentCaptor.forClass(List.class);
        verify(grouper).group(cap.capture());
        assertThat(cap.getValue()).containsExactly(new LabelCount("a".repeat(60), 2), new LabelCount("do g x", 1));
    }

    @Test
    void shortGeminiBackOffSaysBusyNotQuotaUsedUp() throws Exception {
        given(classifier.classify(any())).willThrow(new ClientException(429, "RESOURCE_EXHAUSTED",
                "Quota exceeded {\"retryDelay\":\"30s\"}"));
        classify(body("LABELS", "[]", image("i0", jpeg(10))), "9.9.20.6")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.kind").value("GLOBAL_BUSY"))
                .andExpect(jsonPath("$.detail").value("The demo's AI is busy, try again in a minute."))
                .andExpect(header().string("Retry-After", "30"));
    }
}
