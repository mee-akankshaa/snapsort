package dev.akanksha.snapsort.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;

class LabelGrouperTest {

    private final ChatModel chatModel = mock(ChatModel.class);
    private final LabelGrouper grouper;

    LabelGrouperTest() {
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        grouper = new LabelGrouper(ChatClient.create(chatModel));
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

    private static LabelCount lc(String l, int c) {
        return new LabelCount(l, c);
    }

    @Test
    void groupsLabelsIntoThreeToEightFolders() {
        replies("```json\n{\"folders\":[\"pets\",\"FOOD\",\"beach trips\",\"documents\"],"
                + "\"mapping\":{\"dog\":\"pets\",\"cat\":\"Pets\",\"pizza\":\"food\",\"sea\":\"beach trips\","
                + "\"invoice\":\"documents\"}}\n```");
        GroupResult r = grouper.group(List.of(lc("dog", 3), lc("cat", 2), lc("pizza", 4), lc("sea", 1), lc("invoice", 5)));
        assertThat(r.folders()).containsExactlyInAnyOrder("Pets", "Food", "Beach Trips", "Documents");
        assertThat(r.labelToFolder()).containsEntry("dog", "Pets").containsEntry("cat", "Pets")
                .containsEntry("pizza", "Food").containsEntry("sea", "Beach Trips")
                .containsEntry("invoice", "Documents").hasSize(5);
    }

    @Test
    void labelsTheModelForgotGoToOther() {
        replies("{\"folders\":[\"Pets\",\"Food\",\"Docs\"],\"mapping\":{\"dog\":\"Pets\",\"pizza\":\"Food\","
                + "\"invoice\":\"Docs\",\"cat\":\"Nonexistent\"}}");
        GroupResult r = grouper.group(List.of(lc("dog", 3), lc("pizza", 2), lc("invoice", 2), lc("sunset", 1), lc("cat", 1)));
        assertThat(r.labelToFolder()).containsEntry("dog", "Pets").containsEntry("cat", "Other")
                .containsEntry("sunset", "Other");
        assertThat(r.folders()).containsExactlyInAnyOrder("Pets", "Food", "Docs");
        assertThat(r.labelToFolder().values()).containsAll(r.folders());
    }

    @Test
    void emptyFoldersFromTheModelAreDropped() {
        replies("{\"folders\":[\"Pets\",\"Food\",\"Docs\",\"Empty One\",\"Empty Two\"],"
                + "\"mapping\":{\"dog\":\"Pets\",\"pizza\":\"Food\",\"invoice\":\"Docs\"}}");
        GroupResult r = grouper.group(List.of(lc("dog", 3), lc("pizza", 2), lc("invoice", 1)));
        assertThat(r.folders()).containsExactlyInAnyOrder("Pets", "Food", "Docs");
        assertThat(r.labelToFolder().values()).containsAll(r.folders());
    }

    @Test
    void replyWithTooFewFoldersIsRetriedThenFallsBack() {
        String twoFolders = "{\"folders\":[\"A\",\"B\"],\"mapping\":{\"l1\":\"A\",\"l2\":\"A\",\"l3\":\"B\","
                + "\"l4\":\"B\",\"l5\":\"B\"}}";
        replies(twoFolders, twoFolders);
        GroupResult r = grouper.group(List.of(lc("l1", 5), lc("l2", 4), lc("l3", 3), lc("l4", 2), lc("l5", 1)));
        verify(chatModel, times(2)).call(any(Prompt.class));
        assertThat(r.folders()).containsExactly("L1", "L2", "L3", "L4", "L5");
        assertThat(r.labelToFolder()).containsEntry("l1", "L1").containsEntry("l5", "L5");
    }

    @Test
    void moreThanEightFoldersKeepsTheEightLargestAndMapsTheRestToOther() {
        StringBuilder folders = new StringBuilder();
        StringBuilder mapping = new StringBuilder();
        java.util.ArrayList<LabelCount> labels = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            folders.append(i > 1 ? "," : "").append("\"F").append(i).append("\"");
            mapping.append(i > 1 ? "," : "").append("\"l").append(i).append("\":\"F").append(i).append("\"");
            labels.add(lc("l" + i, i));
        }
        replies("{\"folders\":[" + folders + ",\"Other\"],\"mapping\":{" + mapping + "}}");
        GroupResult r = grouper.group(labels);
        assertThat(r.folders()).hasSize(8).containsExactlyInAnyOrder("F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10");
        assertThat(r.labelToFolder()).containsEntry("l1", "Other").containsEntry("l2", "Other")
                .containsEntry("l10", "F10");
    }

    @Test
    void fewerThanThreeLabelsSkipsTheAiCall() {
        GroupResult r = grouper.group(List.of(lc("golden retriever", 2), lc("pizza", 1)));
        assertThat(r.folders()).containsExactly("Golden Retriever", "Pizza");
        assertThat(r.labelToFolder()).containsEntry("golden retriever", "Golden Retriever")
                .containsEntry("pizza", "Pizza");
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void fewerThanThreeLabelsWorksWithNoKeyConfigured() {
        @SuppressWarnings("unchecked")
        ObjectProvider<ChatModel> none = mock(ObjectProvider.class);
        GroupResult r = new LabelGrouper(none).group(List.of(lc("dog", 1)));
        assertThat(r.folders()).containsExactly("Dog");
    }

    @Test
    void noKeyWithManyLabelsThrowsNotConfigured() {
        @SuppressWarnings("unchecked")
        ObjectProvider<ChatModel> none = mock(ObjectProvider.class);
        assertThatThrownBy(() -> new LabelGrouper(none).group(List.of(lc("a", 1), lc("b", 1), lc("c", 1))))
                .isInstanceOf(AiNotConfiguredException.class);
    }

    @Test
    void emptyInputGivesEmptyResultWithoutAiCall() {
        GroupResult r = grouper.group(List.of());
        assertThat(r.folders()).isEmpty();
        assertThat(r.labelToFolder()).isEmpty();
        verify(chatModel, never()).call(any(Prompt.class));
    }

    @Test
    void malformedReplyRetriesOnceThenUsesOneFolderPerTopLabel() {
        replies("not json at all", "still { broken");
        java.util.ArrayList<LabelCount> labels = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            labels.add(lc("label" + i, i));
        }
        GroupResult r = grouper.group(labels);
        verify(chatModel, times(2)).call(any(Prompt.class));
        assertThat(r.folders()).hasSize(8).contains("Label10", "Label3").doesNotContain("Label1", "Label2", "Other");
        assertThat(r.labelToFolder()).containsEntry("label10", "Label10").containsEntry("label1", "Other")
                .containsEntry("label2", "Other").hasSize(10);
    }

    @Test
    void retrySucceedsAfterOneBadReply() {
        replies("oops", "{\"folders\":[\"A\",\"B\",\"C\"],\"mapping\":{\"x\":\"A\",\"y\":\"B\",\"z\":\"C\"}}");
        GroupResult r = grouper.group(List.of(lc("x", 1), lc("y", 1), lc("z", 1)));
        verify(chatModel, times(2)).call(any(Prompt.class));
        assertThat(r.labelToFolder()).containsEntry("x", "A").containsEntry("z", "C");
    }

    @Test
    void duplicateFoldersAfterCleaningMerge() {
        replies("{\"folders\":[\"pets\",\"PETS\",\"Food\",\"Docs\"],\"mapping\":{\"dog\":\"pets\",\"cat\":\"PETS\","
                + "\"pizza\":\"Food\",\"invoice\":\"Docs\"}}");
        GroupResult r = grouper.group(List.of(lc("dog", 1), lc("cat", 1), lc("pizza", 1), lc("invoice", 1)));
        assertThat(r.folders()).containsExactlyInAnyOrder("Pets", "Food", "Docs");
        assertThat(r.labelToFolder()).containsEntry("dog", "Pets").containsEntry("cat", "Pets");
    }

    @Test
    void tiesAreBrokenByFirstAppearanceAndPromptHasLabelsOnly() {
        java.util.ArrayList<LabelCount> labels = new java.util.ArrayList<>();
        StringBuilder folders = new StringBuilder();
        StringBuilder mapping = new StringBuilder();
        for (int i = 1; i <= 9; i++) {
            folders.append(i > 1 ? "," : "").append("\"F").append(i).append("\"");
            mapping.append(i > 1 ? "," : "").append("\"l").append(i).append("\":\"F").append(i).append("\"");
            labels.add(lc("l" + i, 2));
        }
        replies("{\"folders\":[" + folders + "],\"mapping\":{" + mapping + "}}");
        GroupResult r = grouper.group(labels);
        assertThat(r.folders()).doesNotContain("F9").hasSize(8);
        assertThat(r.labelToFolder()).containsEntry("l9", "Other");
        ArgumentCaptor<Prompt> p = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(p.capture());
        assertThat(p.getValue().getContents()).contains("l1: 2");
    }
}
