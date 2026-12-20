package com.jinsang.transcript.stt;

public interface SttClient {
    SttTranscription transcribe(byte[] audioBytes, String contentType);

    /**
     * 외부 STT 서버의 전사 데이터 및 업로드 오디오를 삭제한다.
     * 삭제 실패가 서비스의 전사 저장 성공을 되돌리지 않도록 Best-effort로 처리한다.
     */
    void deleteExternalTranscript(String externalTranscriptId);
}
