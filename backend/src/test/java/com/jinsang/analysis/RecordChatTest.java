package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.recording.RecordFailure;
import org.junit.jupiter.api.Test;

class RecordChatTest {
    @Test
    void onlyCompleteAssistantTextIsSaved() throws Exception {
        var json = new ObjectMapper();
        var response = json.readTree("""
                {"status":"completed","output":[{"role":"assistant","content":[{"type":"output_text","text":"예시"}]}]}
                """);
        assertThat(RecordChat.parse(response, true)).isEqualTo("예시");
        var chat = json.readTree("""
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"예시"}}]}
                """);
        assertThat(RecordChat.parse(chat, false)).isEqualTo("예시");
        assertThatThrownBy(() -> RecordChat.parse(json.readTree("{}"), true)).isInstanceOf(RecordFailure.class);
        assertThatThrownBy(() -> RecordChat.parse(response, false)).isInstanceOf(RecordFailure.class);
    }
}
