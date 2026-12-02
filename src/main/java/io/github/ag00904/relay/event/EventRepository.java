package io.github.ag00904.relay.event;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class EventRepository {

    private final JdbcTemplate jdbc;

    public EventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the event unless another event already used the same idempotency key.
     *
     * @return true if a new row was inserted
     */
    public boolean insertIfAbsent(UUID id, String type, String payloadJson, String idempotencyKey) {
        return jdbc.update("""
                INSERT INTO event (id, type, payload, idempotency_key)
                VALUES (?, ?, ?::jsonb, ?)
                ON CONFLICT (idempotency_key) DO NOTHING
                """, id, type, payloadJson, idempotencyKey) == 1;
    }

    public Optional<UUID> findIdByIdempotencyKey(String key) {
        return jdbc.queryForList("SELECT id FROM event WHERE idempotency_key = ?", UUID.class, key)
                .stream().findFirst();
    }

    public boolean exists(UUID id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM event WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }
}
