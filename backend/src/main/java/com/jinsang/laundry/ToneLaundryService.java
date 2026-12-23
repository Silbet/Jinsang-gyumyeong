package com.jinsang.laundry;

import com.jinsang.recording.RecordFailure;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
class ToneLaundryService {
    static final int MIN_LENGTH = 2;
    static final int MAX_LENGTH = 300;
    private static final Set<String> ALLOWED_SITUATIONS =
            Set.of("GENERAL", "REFUND", "WAIT", "POLICY", "CLOSING", "RUDE", "RULE");
    private static final Set<String> ALLOWED_CHANNELS = Set.of("SPOKEN", "WRITTEN");
    private static final String DISCLAIMER =
            "변환된 문구는 참고용이에요. 매장 분위기와 실제 상황에 맞게 한두 단어만 편하게 바꿔 써 보세요.";
    private static final String SAFETY_NOTICE =
            "위협이나 신체·성적 침해가 우려되는 상황이라면 말투 조율보다 현장 안전 확보와 주변·관계 기관 도움 요청이 먼저예요.";

    private final ToneRewriteClient client;

    ToneLaundryService(ToneRewriteClient client) {
        this.client = client;
    }

    ToneRewriteResponse rewrite(ToneRewriteRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed()) || request.rawText() == null) {
            throw new RecordFailure(400, "INVALID_TONE_INPUT");
        }
        String raw = request.rawText().strip();
        if (raw.length() < MIN_LENGTH || raw.length() > MAX_LENGTH) {
            throw new RecordFailure(400, "INVALID_TONE_INPUT");
        }
        String situation = request.situation() == null || request.situation().isBlank()
                ? "GENERAL"
                : request.situation().trim().toUpperCase();
        if (!ALLOWED_SITUATIONS.contains(situation)) {
            throw new RecordFailure(400, "INVALID_TONE_INPUT");
        }
        String channel = request.channel() == null || request.channel().isBlank()
                ? "SPOKEN"
                : request.channel().trim().toUpperCase();
        if (!ALLOWED_CHANNELS.contains(channel)) {
            throw new RecordFailure(400, "INVALID_TONE_INPUT");
        }

        boolean safetyMode = detectSafetyRisk(raw);
        ToneRewriteClient.RewriteOutput out = client.rewrite(raw, situation, channel);
        return new ToneRewriteResponse(
                out.engine(),
                safetyMode,
                safetyMode ? SAFETY_NOTICE : null,
                situation,
                channel,
                out.firm(),
                out.gentle(),
                out.deescalate(),
                out.tip(),
                DISCLAIMER);
    }

    static boolean detectSafetyRisk(String raw) {
        String compact = raw.replaceAll("\\s+", "");
        for (String token : new String[] {
                "죽이", "죽여", "죽일", "때리", "때릴", "폭행", "찌르", "찌를", "불지르", "불지를",
                "성추행", "성희롱", "스토킹", "협박", "가만안둬", "가만안두", "가만두지않"
        }) {
            if (compact.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public record ToneRewriteRequest(String rawText, String situation, String channel, Boolean confirmed) {}

    public record ToneRewriteResponse(String engine, boolean safetyMode, String safetyNotice, String situation,
                                      String channel, String firm, String gentle, String deescalate,
                                      String tip, String disclaimer) {}
}
