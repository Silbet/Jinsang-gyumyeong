package com.jinsang.laundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ToneLaundryTest {
    private static final List<String> BANNED_AI_CLICHES = List.of(
            "해당 건은", "하셨을 텐데요", "속상하셨을 텐데요", "정해진 기준에 따라 안내해 드리겠습니다", "소중한 의견 감사",
            "양해 부탁", "도움을 드리겠습니다");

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
    void rewritesInNaturalSpokenAndWrittenKoreanWithoutAiCliches() {
        var client = new OpenAiToneRewriteClient(json, "", "", "");
        assertThat(client.isAiConfigured()).isFalse();
        var controller = new ToneLaundryController(auth, new ToneLaundryService(client));

        // Missing channel defaults to SPOKEN for backward compatibility
        var spokenRes = controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("아까부터 몇 번을 설명했는데요.", "GENERAL", null, true),
                validReq);
        assertThat(spokenRes.getHeaders().getCacheControl()).isEqualTo("no-store");
        var spoken = spokenRes.getBody();
        assertThat(spoken).isNotNull();
        assertThat(spoken.engine()).isEqualTo("RULE_GUIDE");
        assertThat(spoken.channel()).isEqualTo("SPOKEN");
        assertThat(spoken.safetyMode()).isFalse();
        assertThat(spoken.firm()).contains("말씀드린 대로");
        assertThat(spoken.gentle()).contains("헷갈리셨을까요");
        assertThat(spoken.deescalate()).contains("점장님");
        assertThat(spoken.disclaimer()).contains("참고용");

        // WRITTEN channel produces distinct copy-pasteable message/review reply tone
        var written = controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("규정상 환불 절대 안 된다고요.", "REFUND", "WRITTEN", true),
                validReq).getBody();
        assertThat(written).isNotNull();
        assertThat(written.channel()).isEqualTo("WRITTEN");
        assertThat(written.firm()).isNotEqualTo(spoken.firm());

        // A rule-notice about speaker volume must not be misrouted to the rude/yelling branch
        var volume = OpenAiToneRewriteClient.ruleRewrite("스피커 소리 좀 줄여달라고 하고 싶어요.", "RULE", "SPOKEN");
        assertThat(volume.gentle()).contains("같이 쓰시는 공간");

        // Verify all key on-site scenarios in both channels stay free of robotic AI clichés
        List<String[]> samples = List.of(
                new String[] {"아까부터 몇 번을 설명했는데요.", "GENERAL"},
                new String[] {"규정상 환불 절대 안 된다고요.", "REFUND"},
                new String[] {"다들 기다리는데 왜 혼자 난리세요?", "WAIT"},
                new String[] {"반말 좀 하지 마세요, 소리도 그만 지르세요.", "RUDE"},
                new String[] {"얼굴 찍지 마세요, 카메라 끄세요.", "RULE"},
                new String[] {"영업 마감 끝났으니까 내일 오세요.", "CLOSING"},
                new String[] {"안 주면 별점 1점 테러할 거라네요.", "POLICY"},
                new String[] {"사장님 아는 사이라고 공짜로 달래요.", "POLICY"},
                new String[] {"신분증 확인 생략하고 빨리 해달래요.", "POLICY"},
                new String[] {"죄송한데 우리가 주문 하나 빠뜨렸어요.", "GENERAL"},
                new String[] {"그냥 기분이 안 좋네요.", "GENERAL"});
        for (String[] sample : samples) {
            for (String ch : List.of("SPOKEN", "WRITTEN")) {
                var out = OpenAiToneRewriteClient.ruleRewrite(sample[0], sample[1], ch);
                for (String banned : BANNED_AI_CLICHES) {
                    assertThat(out.firm()).doesNotContain(banned);
                    assertThat(out.gentle()).doesNotContain(banned);
                    assertThat(out.deescalate()).doesNotContain(banned);
                }
            }
        }
    }

    @Test
    void distinguishesUrgencyAndRoutineReviewsFromPressureAndThreats() {
        var service = new ToneLaundryService(new OpenAiToneRewriteClient(json, "", "", ""));
        for (String channel : List.of("SPOKEN", "WRITTEN")) {
            var wait = OpenAiToneRewriteClient.ruleRewrite("급해도 빨리빨리 재촉하지 마세요", "WAIT", channel);
            assertThat(wait.firm()).contains("순서");
            var refund = OpenAiToneRewriteClient.ruleRewrite("리뷰에 환불 불가라고 답해야 해요", "REFUND", channel);
            assertThat(refund.firm()).contains("환불");
            for (String text : List.of("죽일 거라고 해요", "때릴 거라고 해요", "칼로 찌를 거래요")) {
                var result = service.rewrite(new ToneLaundryService.ToneRewriteRequest(text, "WAIT", channel, true));
                assertThat(result.safetyMode()).isTrue();
                assertThat(result.safetyNotice()).isNotBlank();
                assertThat(result.deescalate()).contains("안전");
            }
        }
    }

    @Test
    void supportsAiClientOutputAndDetectsSafetyRisk() {
        ToneRewriteClient aiClient = new ToneRewriteClient() {
            @Override public boolean isAiConfigured() { return true; }
            @Override public RewriteOutput rewrite(String rawText, String situation, String channel) {
                assertThat(channel).isEqualTo("SPOKEN");
                return new RewriteOutput(
                        "안전 때문에 여기서 응대하기 어려워요.",
                        "손님, 이렇게 말씀하시면 대화가 어려워요.",
                        "계속 위협하시면 바로 응대 종료하고 경찰에 신고하겠습니다.",
                        "위협 표현에 맞대응하지 않고 안전 경계를 세우는 문구로 정리했어요.",
                        "AI");
            }
        };
        var controller = new ToneLaundryController(auth, new ToneLaundryService(aiClient));

        var body = controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("가만 안 두겠다고 협박하는데 뭐라고 말해요?", "RUDE", "SPOKEN", true),
                validReq).getBody();
        assertThat(body).isNotNull();
        assertThat(body.engine()).isEqualTo("AI");
        assertThat(body.channel()).isEqualTo("SPOKEN");
        assertThat(body.safetyMode()).isTrue();
        assertThat(body.safetyNotice()).contains("현장 안전 확보");
    }

    @Test
    void parsesOpenAiChatAndResponsesJsonStrictlyAndRejectsMalformedOutput() throws Exception {
        var client = new OpenAiToneRewriteClient(json, "https://api.example.invalid/v1/chat/completions", "k", "m");
        assertThat(client.isAiConfigured()).isTrue();
        assertThat(OpenAiToneRewriteClient.SYSTEM_INSTRUCTION).contains("해당 건은").contains("현장 말하기");

        var chatRoot = json.readTree("""
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant",
                 "content":"{\\"firm\\":\\"손님, 이 건은 환불이 안 돼요.\\",\\"gentle\\":\\"죄송한데 대신 교환 봐드릴까요?\\",\\"deescalate\\":\\"점장님 연결해 드릴까요?\\",\\"tip\\":\\"딱딱한 표현을 뺐어요.\\"}"}}]}
                """);
        var parsedChat = client.parseRewriteJson(client.extractModelText(chatRoot, false));
        assertThat(parsedChat.engine()).isEqualTo("AI");
        assertThat(parsedChat.firm()).isEqualTo("손님, 이 건은 환불이 안 돼요.");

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
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", "SPOKEN", true), crossOriginReq))
                .hasMessage("REQUEST_ORIGIN_REJECTED");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", "SPOKEN", true), anonReq))
                .hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", "SPOKEN", false), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("아", "GENERAL", "SPOKEN", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("가".repeat(301), "GENERAL", "SPOKEN", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "UNKNOWN", "SPOKEN", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThatThrownBy(() -> controller.rewrite(
                new ToneLaundryService.ToneRewriteRequest("환불 안 돼요.", "REFUND", "INVALID_CHANNEL", true), validReq))
                .hasMessage("INVALID_TONE_INPUT");
        assertThat(controller.unreadable().getStatusCode().value()).isEqualTo(400);
    }
}
