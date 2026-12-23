package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;

class RecordChatPersistenceTest {
    private final MockHttpServletRequest owner = new MockHttpServletRequest();
    private final MockHttpServletRequest other = new MockHttpServletRequest();
    private final AtomicInteger calls = new AtomicInteger();
    private Function<Object, String> reply = context -> "합성 응답";
    private JdbcTemplate db;
    private RecordChat chat;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE analysis_session(id BIGINT PRIMARY KEY,owner_id BIGINT,status VARCHAR)");
        db.execute("CREATE TABLE analysis_result(id BIGINT,final_session_id BIGINT,revision_id BIGINT,"
                + "verdict VARCHAR,summary VARCHAR,status VARCHAR)");
        db.execute("CREATE TABLE transcript_revision(id BIGINT,session_id BIGINT,employee_speaker VARCHAR,"
                + "user_speaker VARCHAR,mask_state VARCHAR,confirmed_at TIMESTAMP)");
        db.execute("CREATE TABLE utterance(revision_id BIGINT,speaker VARCHAR,redacted_text VARCHAR,"
                + "origin VARCHAR,seq_no INT)");
        db.execute("CREATE TABLE chat_message(result_id BIGINT,seq_no INT,turn_key VARCHAR,role VARCHAR,"
                + "content VARCHAR,status VARCHAR, UNIQUE(result_id,seq_no), UNIQUE(result_id,turn_key,role))");
        db.update("INSERT INTO analysis_session VALUES(1,10,'COMPLETED'),(2,10,'PROCESSING')");
        db.update("INSERT INTO analysis_result VALUES(3,1,4,'NEITHER','가상 요약','SUCCEEDED')");
        db.update("INSERT INTO transcript_revision VALUES(4,1,'A','B','REVIEWED',CURRENT_TIMESTAMP)");
        db.update("INSERT INTO utterance VALUES(4,'A','[가림]','STT',1),(5,'B','다른 기록','STT',1)");
        var auth = mock(SessionAuth.class);
        when(auth.isSameOriginMutation(any())).thenReturn(true);
        when(auth.authenticatedMemberId(owner)).thenReturn(Optional.of(10L));
        when(auth.authenticatedMemberId(other)).thenReturn(Optional.of(11L));
        chat = new RecordChat(auth, db, new TransactionTemplate(new DataSourceTransactionManager(ds)),
                new ObjectMapper(), "", "", "") {
            @Override String answer(Object context) {
                calls.incrementAndGet();
                assertThat(context.toString()).contains("[가림]").doesNotContain("다른 기록");
                return reply.apply(context);
            }
        };
    }

    private RecordChat.Question question() {
        return new RecordChat.Question(UUID.randomUUID(), "합성 질문", true);
    }

    @Test
    void verifiesOwnerEvenWhileBusyAndSavesOnlyOnePairPerKey() {
        var q = question();
        reply = context -> {
            assertThatThrownBy(() -> chat.ask("1", q, other)).hasMessage("RECORD_NOT_FOUND");
            assertThatThrownBy(() -> chat.ask("1", q, owner)).hasMessage("CHAT_BUSY");
            return "가상 답변";
        };
        assertThatThrownBy(() -> chat.ask("2", q, owner)).hasMessage("RECORD_NOT_FOUND");
        var saved = chat.ask("1", q, owner).getBody();
        assertThat(saved).extracting(RecordChat.Message::role).containsExactly("USER", "ASSISTANT");
        assertThat(chat.ask("1", q, owner).getBody()).isEqualTo(saved);
        assertThatThrownBy(() -> chat.ask("1", new RecordChat.Question(q.turnKey(), "수정", true), owner))
                .hasMessage("CHAT_CONFLICT");
        assertThat(calls.get()).isOne();
        reply = context -> {
            assertThat(context.toString()).contains("가상 답변");
            return "두 번째 답변";
        };
        chat.ask("1", question(), owner);
        assertThat(chat.list("1", owner).getBody()).extracting(RecordChat.Message::seq).containsExactly(1, 2, 3, 4);
        assertThat(db.queryForObject("SELECT verdict FROM analysis_result", String.class)).isEqualTo("NEITHER");
    }

    @Test
    void failedAnswerCanBeRetriedButDeletionPreventsLateWrite() {
        var q = question();
        reply = context -> { throw new RecordFailure(502, "CHAT_UNAVAILABLE"); };
        assertThatThrownBy(() -> chat.ask("1", q, owner)).hasMessage("CHAT_UNAVAILABLE");
        assertThat(chat.list("1", owner).getBody()).isEmpty();
        reply = context -> {
            db.update("DELETE FROM analysis_session WHERE id=1");
            return "지연 응답";
        };
        assertThatThrownBy(() -> chat.ask("1", q, owner)).hasMessage("RECORD_NOT_FOUND");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM chat_message", Integer.class)).isZero();
        assertThat(calls.get()).isEqualTo(2);
    }
}
