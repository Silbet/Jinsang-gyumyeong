package com.jinsang.laundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ToneLaundryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MockHttpServletRequest validReq = new MockHttpServletRequest("POST", "/api/v1/tone-laundry/rewrite");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("POST", "/api/v1/tone-laundry/rewrite");
    private final MockHttpServletRequest crossOriginReq = new MockHttpServletRequest("POST", "/api/v1/tone-laundry/rewrite");

    private SessionAuth auth;

    @BeforeEach
    void setup() {
        auth = mock(SessionAuth.class);
        when(auth.isSameOriginMutation(validReq)).thenReturn(true);
        when(auth.isSameOriginMutation(anonReq)).thenReturn(true);
        when(auth.isSameOriginMutation(crossOriginReq)).thenReturn(false);
        when(auth.authenticatedMemberId(validReq)).thenReturn(Optional.of(77L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());
        when(auth.authenticatedMemberId(crossOriginReq)).thenReturn(Optional.of(77L));
    }

    @Test
    void rewritesRepeatedExplanationWithRuleGuideWhenAiIsNotConfigured() {
        var client = new OpenAiToneRewriteClient(json, "", "", "");
        assertThat(client.isAiConfigured()).isFalse();
        var controller = new ToneLaundryController(auth, new ToneLaundryService(client));

        var response = controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("아까부터 몇 번을 설명했는데요.", "GENERAL", true),
                validReq);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.engine()).isEqualTo("RULE_GUIDE");
        assertThat(body.safetyMode()).isFalse();
        assertThat(body.firm()).isEqualTo("앞서 안내해 드린 기준에 따라 처리하겠습니다.");
        assertThat(body.gentle()).isEqualTo("다시 한번 안내해 드릴게요.");
        assertThat(body.deescalate()).isNotBlank();
        assertThat(body.tip()).isNotBlank();
        assertThat(body.disclaimer()).contains("참고용");
    }

    @Test
    void supportsAiClientOutputAndDetectsSafetyRisk() {
        ToneRewriteClient aiClient = new ToneRewriteClient() {
            @Override public boolean isAiConfigured() { return true; }
            @Override public RewriteOutput rewrite(String rawText, String situation) {
                return new RewriteOutput(
                        "안전상 더 이상의 응대는 어렵습니다.",
                        "차분히 말씀해 주시지 않으면 도와드리기 어려워요.",
                        "현장 안전을 위해 잠시 대화를 멈추고 담당자를 연결해 드리겠습니다.",
                        "위협 표현에 맞대응하지 않고 안전 경계를 세우는 문구로 정리했어요.",
                        "AI");
            }
        };
        var controller = new ToneLaundryController(auth, new ToneLaundryService(aiClient));

        var body = controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("가만 안 두겠다고 협박하는데 뭐라고 말해요?", "POLICY", true),
                validReq).getBody();
        assertThat(body).isNotNull();
        assertThat(body.engine()).isEqualTo("AI");
        assertThat(body.safetyMode()).isTrue();
        assertThat(body.safetyNotice()).contains("현장 안전 확보");
    }

    @Test
    void parsesOpenAiChatAndResponsesJsonStrictlyAndRejectsMalformedOutput() throws Exception {
        var client = new OpenAiToneRewriteClient(json, "https://api.example.invalid/v1/chat/completions", "k", "m");
        assertThat(client.isAiConfigured()).isTrue();

        var chatRoot = json.readTree("""
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant",
                 "content":"{\\"firm\\":\\"기준대로 처리하겠습니다.\\",\\"gentle\\":\\"다시 안내해 드릴게요.\\",\\"deescalate\\":\\"답답하셨을 텐데요.\\",\\"tip\\":\\"공격 표현을 뺐어요.\\"}"}}]}
                """);
        var parsedChat = client.parseRewriteJson(client.extractModelText(chatRoot, false));
        assertThat(parsedChat.engine()).isEqualTo("AI");
        assertThat(parsedChat.firm()).isEqualTo("기준대로 처리하겠습니다.");

        var respRoot = json.readTree("""
                {"status":"completed","output":[{"role":"assistant","content":[
                 {"type":"output_text","text":"```json\\n{\\"firm\\":\\"A\\",\\"gentle\\":\\"B\\",\\"deescalate\\":\\"C\\",\\"tip\\":\\"D\\"}\\n```"}]}]}
                """);
        var parsedResp = client.parseRewriteJson(client.extractModelText(respRoot, true));
        assertThat(parsedResp.gentle()).isEqualTo("B");

        assertThatThrownBy(() -> client.parseRewriteJson("{\"firm\":\"only-one\"}"))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("INVALID_TONE_RESPONSE");
        assertThatThrownBy(() -> client.parseRewriteJson("not-json"))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("INVALID_TONE_RESPONSE");
    }

    @Test
    void rejectsUnauthorizedCrossOriginUnconfirmedOrInvalidInputs() {
        var controller = new ToneLaundryController(auth, new ToneLaundryService(new OpenAiToneRewriteClient(json, "", "", "")));

        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", true), crossOriginReq))
                .hasMessage("REQUEST_ORIGIN_REJECTED");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", true), anonReq))
                .hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", false), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("아", "GENERAL", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("가".repeat(301), "GENERAL", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "UNKNOWN", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThat(controller.unreadable().getStatusCode().value()).isEqualTo(400);
    }
}
