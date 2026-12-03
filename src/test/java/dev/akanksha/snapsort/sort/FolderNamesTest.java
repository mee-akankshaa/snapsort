package dev.akanksha.snapsort.sort;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class FolderNamesTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "  food/drinks |Food Drinks",
            "pets: dogs?|Pets Dogs",
            "RECEIPTS|Receipts",
                        "trip\\back|Trip Back",
            "a<b>c|A B C",
            "a\"b|A B",
            "many    spaces here|Many Spaces Here"
    })
    void cleansNamesToTitleCase(String raw, String expected) {
        assertThat(FolderNames.clean(raw)).isEqualTo(expected);
    }

    /** Shared parity table: the same cases live in e2e/fsops.spec.js. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "..|Other",
            ".|Other",
            "...hidden...|Hidden",
            ". . a . .|A",
            "café|Café",
            "aux.photos|Aux.photos Files",
            "Con.TXT|Con.txt Files",
            "nul .x|Nul .x Files",
            "lpt1.a.b|Lpt1.a.b Files",
            "con.|Con Files",
            "x.con|X.con",
            "console.txt|Console.txt",
            "con|Con Files",
            "CON|Con Files",
            "LPT1|Lpt1 Files",
            "com9|Com9 Files",
            "aux|Aux Files",
            "console|Console",
            "com0|Com0",
            "food.|Food"
    })
    void parityTable(String raw, String expected) {
        assertThat(FolderNames.clean(raw)).isEqualTo(expected);
    }

    @Test
    void emojiAtFortyCharBoundaryIsKeptWhole() {
        String raw = "a".repeat(39) + "\uD83D\uDE00";
        assertThat(FolderNames.clean(raw)).isEqualTo("A" + "a".repeat(38) + "\uD83D\uDE00");
    }

    @Test
    void emojiPastTheBoundaryIsDroppedNotSplit() {
        String raw = "a".repeat(40) + "\uD83D\uDE00";
        assertThat(FolderNames.clean(raw)).isEqualTo("A" + "a".repeat(39));
        String raw2 = "a".repeat(39) + "\uD83D\uDE00\uD83D\uDE00";
        assertThat(FolderNames.clean(raw2)).isEqualTo("A" + "a".repeat(38) + "\uD83D\uDE00");
    }

    @Test
    void nonAsciiWhitespaceIsNotCollapsed() {
        assertThat(FolderNames.clean("a\u00A0b")).isEqualTo("A\u00a0b");
    }

    @ParameterizedTest
    @ValueSource(strings = {"  ", "***", "/\\:*?\"<>|", "\t\n"})
    @NullAndEmptySource
    void blankOrFullyStrippedBecomesOther(String raw) {
        assertThat(FolderNames.clean(raw)).isEqualTo(FolderNames.OTHER);
    }

    @Test
    void truncatesToFortyCharacters() {
        String cleaned = FolderNames.clean("a".repeat(60));
        assertThat(cleaned).hasSize(40);
        assertThat(cleaned).isEqualTo("A" + "a".repeat(39));
    }

    @Test
    void trimsAgainAfterTruncation() {
        String raw = "a".repeat(39) + " b";
        assertThat(FolderNames.clean(raw)).isEqualTo("A" + "a".repeat(38));
    }

    @Test
    void stripsControlCharacters() {
        assertThat(FolderNames.clean("ab\u0007cd")).isEqualTo("Ab Cd");
    }

    @Test
    void cleanAllDropsOtherAndCaseInsensitiveDuplicatesKeepingOrder() {
        List<String> result = FolderNames.cleanAll(Arrays.asList("food", "Food", "other", "Pets"));
        assertThat(result).containsExactly("Food", "Pets");
    }

    @Test
    void cleanAllHandlesNullAndEmptyInput() {
        assertThat(FolderNames.cleanAll(null)).isEmpty();
        assertThat(FolderNames.cleanAll(Arrays.asList("  ", "***", "Beach"))).containsExactly("Beach");
    }
}
