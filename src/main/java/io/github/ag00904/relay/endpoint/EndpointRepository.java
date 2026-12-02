package io.github.ag00904.relay.endpoint;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class EndpointRepository {

    private static final RowMapper<Endpoint> MAPPER = (rs, i) -> new Endpoint(
            rs.getObject("id", UUID.class),
            rs.getString("url"),
            rs.getString("secret"),
            toList(rs.getArray("event_types")),
            rs.getBoolean("active"),
            rs.getObject("created_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public EndpointRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Endpoint insert(String url, String secret, List<String> eventTypes) {
        UUID id = UUID.randomUUID();
        // string_to_array avoids driver-specific array binding; event types are validated to contain no commas.
        jdbc.update("""
                INSERT INTO endpoint (id, url, secret, event_types)
                VALUES (?, ?, ?, string_to_array(?, ','))
                """, id, url, secret, String.join(",", eventTypes));
        return findById(id).orElseThrow();
    }

    public Optional<Endpoint> findById(UUID id) {
        return jdbc.query("SELECT * FROM endpoint WHERE id = ?", MAPPER, id).stream().findFirst();
    }

    public List<Endpoint> findAll() {
        return jdbc.query("SELECT * FROM endpoint ORDER BY created_at", MAPPER);
    }

    public boolean setActive(UUID id, boolean active) {
        return jdbc.update("UPDATE endpoint SET active = ? WHERE id = ?", active, id) == 1;
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
