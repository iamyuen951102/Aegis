package com.aegis.infrastructure.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.aegis.infrastructure.ledger.DecisionOutboxEntity;
import com.aegis.infrastructure.ledger.DecisionOutboxRepository;
import com.aegis.infrastructure.ledger.OutboxStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class OutboxDispatcherTest {

    @Autowired
    private DecisionOutboxRepository repository;

    private DecisionOutboxEntity persist(String decisionId) {
        return repository.save(new DecisionOutboxEntity(decisionId, "{\"k\":1}", Instant.now()));
    }

    @Test
    void successMarksSent() {
        DecisionOutboxEntity record = persist("01AAAAAAAAAAAAAAAAAAAAAAAA");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> { }, 50, 5);

        assertEquals(1, dispatcher.dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.SENT, reloaded.getStatus());
        assertNotNull(reloaded.getSentAt());
        assertNull(reloaded.getNextRetryAt());
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        DecisionOutboxEntity record = persist("01BBBBBBBBBBBBBBBBBBBBBBBB");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> {
            throw new IllegalStateException("broker down");
        }, 50, 5);

        assertEquals(0, dispatcher.dispatchPending());

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.NEW, reloaded.getStatus());
        assertEquals(1, reloaded.getRetryCount());
        assertNotNull(reloaded.getNextRetryAt());
        assertEquals("broker down", reloaded.getLastError());
    }

    @Test
    void failureBeyondMaxRetriesMarksFailed() {
        DecisionOutboxEntity record = persist("01CCCCCCCCCCCCCCCCCCCCCCCC");
        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> {
            throw new IllegalStateException("poison");
        }, 50, 1);

        dispatcher.dispatchPending();

        DecisionOutboxEntity reloaded = repository.findById(record.getId()).orElseThrow();
        assertEquals(OutboxStatus.FAILED, reloaded.getStatus());
        assertNull(reloaded.getNextRetryAt());
    }

    @Test
    void recordsScheduledForFutureAreNotDispatched() {
        DecisionOutboxEntity record = persist("01DDDDDDDDDDDDDDDDDDDDDDDD");
        record.markFailed("boom", 5, Instant.now().plusSeconds(600));
        repository.save(record);

        OutboxDispatcher dispatcher = new OutboxDispatcher(repository, (id, payload) -> { }, 50, 5);

        assertEquals(0, dispatcher.dispatchPending());
        assertEquals(OutboxStatus.NEW, repository.findById(record.getId()).orElseThrow().getStatus());
    }
}
