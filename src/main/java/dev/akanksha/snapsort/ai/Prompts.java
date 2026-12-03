package dev.akanksha.snapsort.ai;

import dev.akanksha.snapsort.ai.ClassifyRequest.Mode;
import java.util.List;
import java.util.stream.Collectors;

/** Prompt wording for the classifier. Only ids are ever mentioned, never file names. */
final class Prompts {

    private Prompts() {
    }

    static String system(Mode mode, List<String> allowed) {
        if (mode == Mode.CATEGORIES) {
            return "You sort images into folders. Each image has an id. Allowed categories: "
                    + allowed.stream().map(c -> "\"" + c + "\"").collect(Collectors.joining(", "))
                    + ". Choose exactly one allowed category per image; use \"Other\" when none fits. "
                    + "Reply with JSON only, no prose: "
                    + "[{\"id\":\"i0\",\"category\":\"<allowed category>\",\"confidence\":<0.0-1.0>}]. "
                    + "Return one entry for every image id.";
        }
        return "You describe images for grouping. Each image has an id. Give each image a 1 to 3 word "
                + "lowercase label naming its main subject (a noun phrase, no punctuation). "
                + "Reply with JSON only, no prose: [{\"id\":\"i0\",\"label\":\"<label>\"}]. "
                + "Return one entry for every image id.";
    }

    static String user(List<String> ids) {
        return "The attached images, in order, have these ids: " + String.join(", ", ids)
                + ". Image number N of the attachments has the Nth id in that list.";
    }
}
