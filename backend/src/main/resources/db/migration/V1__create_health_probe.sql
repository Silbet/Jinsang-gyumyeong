-- 개발용 연결 점검: 스키마 적용 여부 및 utf8mb4 왕복 확인. 실제 사용자 자료를 쓰지 않는다.
CREATE TABLE app_health_probe (
    id SMALLINT PRIMARY KEY,
    marker VARCHAR(32) NOT NULL
);

INSERT INTO app_health_probe (id, marker) VALUES (1, '진상규명 🔎');
