package dev.akanksha.snapsort.web;

import com.google.genai.errors.ApiException;
import dev.akanksha.snapsort.ai.AiNotConfiguredException;
import dev.akanksha.snapsort.ai.ClassifyRequest;
import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import dev.akanksha.snapsort.ai.ClassifyRequest.Thumb;
import dev.akanksha.snapsort.ai.ClassifyResult;
import dev.akanksha.snapsort.ai.GroupResult;
import dev.akanksha.snapsort.ai.ImageClassifier;
import dev.akanksha.snapsort.ai.LabelCount;
import dev.akanksha.snapsort.ai.LabelGrouper;
import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import dev.akanksha.snapsort.limits.QuotaGuard;
import dev.akanksha.snapsort.limits.VisitorLimiter;
import dev.akanksha.snapsort.sort.FolderNames;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The AI endpoints. Order per request: validate, check AI is configured, charge the visitor
 * (one request + images + rate; both endpoints), take one
 * global AI request, call the model. A model failure is not refunded (kept simple on purpose).
 * Logs hold counts and outcomes only, never names or bytes.
 */
@RestController
class SortController {

    private static final Logger log = LoggerFactory.getLogger(SortController.class);
    private static final Pattern ID = Pattern.compile("i\\d{1,2}");
    private static final int MAX_THUMB_BYTES = 100 * 1024;
    private static final int MAX_LABELS = 300;
    private static final int MAX_CATEGORIES = 20;
    private static final int MAX_VISITOR_KEY = 64;

    private final ImageClassifier classifier;
    private final LabelGrouper grouper;
    private final VisitorLimiter limiter;
    private final QuotaGuard guard;
    private final SnapSortProperties props;

    SortController(ImageClassifier classifier, LabelGrouper grouper, VisitorLimiter limiter, QuotaGuard guard,
            SnapSortProperties props) {
        this.classifier = classifier;
        this.grouper = grouper;
        this.limiter = limiter;
        this.guard = guard;
        this.props = props;
    }

    record ImageIn(String id, String jpegBase64) {
    }

    record ClassifyIn(Mode mode, List<String> categories, List<ImageIn> images) {
    }

    record ClassifyOut(List<ClassifyResult.Item> items, int remainingToday) {
    }

    record GroupIn(List<LabelCount> labels) {
    }

    record LimitsOut(int remainingToday) {
    }

    @PostMapping("/api/classify")
    ClassifyOut classify(@RequestBody ClassifyIn in, HttpServletRequest http) {
        ClassifyRequest req = validate(in);
        String visitor = visitorKey(http);
        classifier.ensureConfigured();
        limiter.charge(visitor, req.images().size());
        guard.acquire();
        ClassifyResult result = callModel(() -> classifier.classify(req));
        log.info("classify ok: {} images", req.images().size());
        return new ClassifyOut(result.items(), limiter.remainingToday(visitor));
    }

    @PostMapping("/api/group")
    GroupResult group(@RequestBody GroupIn in, HttpServletRequest http) {
        if (in == null || in.labels() == null || in.labels().isEmpty() || in.labels().size() > MAX_LABELS) {
            throw new BadRequestException("Send between 1 and " + MAX_LABELS + " labels");
        }
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (LabelCount l : in.labels()) {
            String label = l == null ? "" : ImageClassifier.cleanLabel(l.label());
            if (label.isEmpty() || l.count() < 1) {
                throw new BadRequestException("Each label needs a name and a count of at least 1");
            }
            merged.merge(label, l.count(), Integer::sum);
        }
        List<LabelCount> labels = new ArrayList<>();
        merged.forEach((label, count) -> labels.add(new LabelCount(label, count)));
        grouper.ensureConfigured();
        limiter.charge(visitorKey(http), 0);
        guard.acquire();
        GroupResult result = callModel(() -> grouper.group(labels));
        log.info("group ok: {} labels", labels.size());
        return result;
    }

    @GetMapping("/api/limits")
    LimitsOut limits(HttpServletRequest http) {
        return new LimitsOut(limiter.remainingToday(visitorKey(http)));
    }

    private ClassifyRequest validate(ClassifyIn in) {
        if (in == null || in.mode() == null) {
            throw new BadRequestException("Missing mode");
        }
        List<ImageIn> images = in.images();
        if (images == null || images.isEmpty()) {
            throw new BadRequestException("Send at least one image");
        }
        if (images.size() > props.maxImagesPerRequest()) {
            throw new BadRequestException("At most " + props.maxImagesPerRequest() + " images per request");
        }
        List<String> categories = List.of();
        if (in.mode() == Mode.CATEGORIES) {
            if (in.categories() != null && in.categories().size() > MAX_CATEGORIES) {
                throw new BadRequestException("Use at most " + MAX_CATEGORIES + " categories");
            }
            categories = FolderNames.cleanAll(in.categories());
            if (categories.isEmpty()) {
                throw new BadRequestException("Send at least one category");
            }
        }
        Set<String> seen = new HashSet<>();
        List<Thumb> thumbs = new ArrayList<>();
        for (ImageIn img : images) {
            if (img == null || img.id() == null || !ID.matcher(img.id()).matches()) {
                throw new BadRequestException("Image ids must look like i0, i1, ...");
            }
            if (!seen.add(img.id())) {
                throw new BadRequestException("Image ids must be unique");
            }
            thumbs.add(new Thumb(img.id(), decode(img.jpegBase64())));
        }
        return new ClassifyRequest(in.mode(), categories, thumbs);
    }

    private static byte[] decode(String base64) {
        // Reject on the encoded length first so an oversized string is never decoded into memory.
        if (base64 == null || base64.isEmpty() || base64.length() > (MAX_THUMB_BYTES + 2) / 3 * 4) {
            throw new BadRequestException("Image data missing or too large");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Image data is not valid base64");
        }
        if (bytes.length > MAX_THUMB_BYTES) {
            throw new BadRequestException("Image preview too large");
        }
        if (bytes.length < 3 || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8 || (bytes[2] & 0xFF) != 0xFF) {
            throw new BadRequestException("Image preview must be a JPEG");
        }
        return bytes;
    }

    private <T> T callModel(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (AiNotConfiguredException e) {
            throw e;
        } catch (RuntimeException e) {
            ApiException api = findApiException(e);
            if (api != null && api.code() == 429) {
                java.time.Duration delay = QuotaGuard.parseRetryDelay(api.message());
                guard.backOff(delay);
                log.warn("Gemini quota hit (429), backing off {}s", delay.toSeconds());
                throw new LimitExceededException(Kind.GLOBAL_DAILY, delay);
            }
            log.warn("AI call failed: {}{}", e.getClass().getSimpleName(),
                    api != null ? " (HTTP " + api.code() + " " + api.status() + ": " + googleReason(api) + ")" : "");
            throw new AiUnavailableException(e);
        }
    }

    private static ApiException findApiException(Throwable t) {
        for (int depth = 0; t != null && depth < 10; depth++, t = t.getCause()) {
            if (t instanceof ApiException api) {
                return api;
            }
        }
        return null;
    }

    /**
     * The LAST X-Forwarded-For entry: Render's proxy appends the real client address, while anything
     * before it is client-supplied and spoofable. No header: the socket address.
     */
    static String visitorKey(HttpServletRequest http) {
        String xff = http.getHeader("X-Forwarded-For");
        if (xff != null) {
            String last = xff.substring(xff.lastIndexOf(',') + 1).trim();
            if (!last.isEmpty()) {
                return last.length() > MAX_VISITOR_KEY ? last.substring(0, MAX_VISITOR_KEY) : last;
            }
        }
        return http.getRemoteAddr();
    }

    /** Google's own short reason (e.g. "User location is not supported"); it never contains request data. */
    private static String googleReason(com.google.genai.errors.ApiException api) {
        String m = api.message() == null ? "" : api.message().replaceAll("AQ\\.[A-Za-z0-9_-]+|AIza[0-9A-Za-z_-]+", "<key>");
        return m.length() > 160 ? m.substring(0, 160) : m;
    }

}
