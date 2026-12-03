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

    static String groupSystem() {
        return "You organise image labels into folders. You are given labels with how many images have each. "
                + "Choose between 3 and 8 short folder names (1 to 3 words) that cover the labels, "
                + "and assign every label to exactly one folder; use \"Other\" for labels that fit nowhere. "
                + "Reply with JSON only, no prose: "
                + "{\"folders\":[\"<folder>\"],\"mapping\":{\"<label>\":\"<folder or Other>\"}}.";
    }

    static String groupUser(List<LabelCount> labels) {
        return "Labels (label: count):\n" + labels.stream()
                .map(l -> l.label() + ": " + l.count()).collect(Collectors.joining("\n"));
    }
}
