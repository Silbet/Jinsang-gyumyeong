package com.jinsang.transcript.audio;

import java.util.Optional;

/**
 * recordId에 연결된 비공개 원본 음성 저장소 조회 포트.
 * 서버가 소유권을 검사하고 전사를 선점한 뒤 동의가 확인된 원본만 읽는다.
 */
public interface AudioStorage {
    Optional<StoredAudio> loadOriginalAudio(long recordId);
}
