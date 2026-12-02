package io.github.ag00904.relay.delivery;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The delivery table doubles as a job queue. Workers claim due rows with
 * {@code FOR UPDATE SKIP LOCKED}, so any number of worker threads or app instances can poll
 * concurrently without two of them ever taking the same row.
 */
@Repository
public class DeliveryRepository {

    private static final RowMapper<DeliveryView> VIEW = (rs, i) -> new DeliveryView(
            rs.getObject("id", UUID.class),
            rs.getObject("event_id", UUID.class),
            rs.getObject("endpoint_id", UUID.class),
            DeliveryStatus.valueOf(rs.getString("status")),
            rs.getInt("attempts"),
            rs.getObject("next_attempt_at", OffsetDateTime.class),
            (Integer) rs.getObject("last_status_code"),
            rs.getString("last_error"),
            rs.getObject("delivered_at", OffsetDateTime.class),
            rs.getObject("created_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public DeliveryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates one PENDING delivery per active endpoint subscribed to the event's type (or to "*"). */
    public int fanOut(UUID eventId, String eventType) {
        return jdbc.update("""
                INSERT INTO delivery (id, event_id, endpoint_id, status)
                SELECT gen_random_uuid(), ?, e.id, 'PENDING'
                FROM endpoint e
                WHERE e.active AND (? = ANY (e.event_types) OR '*' = ANY (e.event_types))
                ON CONFLICT (event_id, endpoint_id) DO NOTHING
                """, eventId, eventType);
    }

    /**
     * Atomically leases up to {@code limit} due deliveries. Rows whose lease expired (worker crashed)
     * are picked up again. Every claimed row gets the same fresh lease token, which later updates must
     * present, so a slow worker whose lease ran out cannot overwrite a newer result.
     */
    public List<ClaimedDelivery> claimDue(int limit, Duration lease) {
        UUID token = UUID.randomUUID();
        return jdbc.query("""
                WITH due AS (
                    SELECT id FROM delivery
                    WHERE (status IN ('PENDING', 'RETRY') AND next_attempt_at <= now())
                       OR (status = 'IN_FLIGHT' AND lease_until < now())
                    ORDER BY next_attempt_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE delivery d
                    SET status = 'IN_FLIGHT',
                        lease_token = ?,
                        lease_until = now() + make_interval(secs => ?),
                        attempts = d.attempts + 1
                    FROM due
                    WHERE d.id = due.id
                    RETURNING d.id, d.attempts, d.lease_token, d.event_id, d.endpoint_id
                )
                SELECT c.id, c.attempts, c.lease_token, c.event_id,
                       ev.type AS event_type, ev.payload::text AS payload,
                       ep.url, ep.secret
                FROM claimed c
                JOIN event ev ON ev.id = c.event_id
                JOIN endpoint ep ON ep.id = c.endpoint_id
                """, (rs, i) -> new ClaimedDelivery(
                rs.getObject("id", UUID.class),
                rs.getInt("attempts"),
                rs.getObject("lease_token", UUID.class),
                rs.getObject("event_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("payload"),
                rs.getString("url"),
                rs.getString("secret")), limit, token, (double) lease.toSeconds());
    }

    /** @return false if the lease was lost (another worker now owns the row) */
    public boolean markDelivered(UUID id, UUID leaseToken, int statusCode) {
        return jdbc.update("""
                UPDATE delivery
                SET status = 'DELIVERED', delivered_at = now(), last_status_code = ?, last_error = NULL,
                    lease_token = NULL, lease_until = NULL
                WHERE id = ? AND lease_token = ? AND status = 'IN_FLIGHT'
                """, statusCode, id, leaseToken) == 1;
    }

    /** Schedules another attempt after {@code delay}, or marks the delivery DEAD when {@code dead} is true. */
    public boolean markFailed(UUID id, UUID leaseToken, Integer statusCode, String error, boolean dead, Duration delay) {
        return jdbc.update("""
                UPDATE delivery
                SET status = ?, last_status_code = ?, last_error = ?,
                    next_attempt_at = now() + make_interval(secs => ?),
                    lease_token = NULL, lease_until = NULL
                WHERE id = ? AND lease_token = ? AND status = 'IN_FLIGHT'
                """, dead ? "DEAD" : "RETRY", statusCode, truncate(error), delay.toMillis() / 1000.0,
                id, leaseToken) == 1;
    }

    public void recordAttempt(UUID deliveryId, int attemptNo, Integer statusCode, String error, long durationMs) {
        jdbc.update("""
                INSERT INTO delivery_attempt (delivery_id, attempt_no, status_code, error, duration_ms)
                VALUES (?, ?, ?, ?, ?)
                """, deliveryId, attemptNo, statusCode, truncate(error), durationMs);
    }

    /** Puts a finished (DELIVERED or DEAD) delivery back on the queue. */
    public boolean replay(UUID id) {
        return jdbc.update("""
                UPDATE delivery
                SET status = 'PENDING', attempts = 0, next_attempt_at = now(), last_error = NULL
                WHERE id = ? AND status IN ('DELIVERED', 'DEAD')
                """, id) == 1;
    }

    public Optional<DeliveryView> findById(UUID id) {
        return jdbc.query("SELECT * FROM delivery WHERE id = ?", VIEW, id).stream().findFirst();
    }

    public List<DeliveryView> findByEvent(UUID eventId) {
        return jdbc.query("SELECT * FROM delivery WHERE event_id = ? ORDER BY created_at", VIEW, eventId);
    }

    public List<AttemptView> attempts(UUID deliveryId) {
        return jdbc.query("""
                SELECT attempt_no, status_code, error, duration_ms, attempted_at
                FROM delivery_attempt WHERE delivery_id = ? ORDER BY attempt_no, id
                """, (rs, i) -> new AttemptView(
                rs.getInt("attempt_no"),
                (Integer) rs.getObject("status_code"),
                rs.getString("error"),
                rs.getLong("duration_ms"),
                rs.getObject("attempted_at", OffsetDateTime.class)), deliveryId);
    }

    public Map<String, Long> countByStatus() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (DeliveryStatus s : DeliveryStatus.values()) {
            counts.put(s.name(), 0L);
        }
        jdbc.query("SELECT status, count(*) AS n FROM delivery GROUP BY status",
                rs -> {
                    counts.put(rs.getString("status"), rs.getLong("n"));
                });
        return counts;
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
