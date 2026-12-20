package com.jinsang.transcript.audio;

import java.util.Optional;

/**
 * recordId에 연결된 비공개 원본 음성 저장소 조회 포트.
 * 원본 파일 저장 계층이 연결되기 전에는 기본 미연결 구현체가 503을 반환한다.
 */
public interface AudioStorage {
    Optional<StoredAudio> loadOriginalAudio(long recordId);
}
