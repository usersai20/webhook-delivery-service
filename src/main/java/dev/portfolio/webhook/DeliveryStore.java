package dev.portfolio.webhook;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class DeliveryStore {
    private final JdbcTemplate db;

    DeliveryStore(JdbcTemplate db) {
        this.db = db;
    }

    UUID enqueue(String payload, long now) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO deliveries (id, payload, status, attempt_count, due_at, lease_until)
                VALUES (?, ?, 'QUEUED', 0, ?, 0)
                """, id.toString(), payload, now);
        return id;
    }

    @Transactional
    public Optional<Job> claim(long now, long leaseMillis) {
        var jobs = db.query("""
                SELECT id, payload, attempt_count FROM deliveries
                WHERE status IN ('QUEUED', 'RETRYING') AND due_at <= ?
                ORDER BY due_at, id LIMIT 1
                """, (row, index) -> new Job(row.getString("id"), row.getString("payload"),
                        row.getInt("attempt_count") + 1), now);
        if (jobs.isEmpty()) {
            return Optional.empty();
        }

        Job job = jobs.getFirst();
        int updated = db.update("""
                UPDATE deliveries SET status = 'SENDING', attempt_count = ?, lease_until = ?
                WHERE id = ? AND attempt_count = ? AND status IN ('QUEUED', 'RETRYING')
                """, job.attempt(), now + leaseMillis, job.id(), job.attempt() - 1);
        if (updated == 0) {
            return Optional.empty();
        }
        db.update("""
                INSERT INTO delivery_attempts (delivery_id, attempt_number, started_at, outcome)
                VALUES (?, ?, ?, 'SENDING')
                """, job.id(), job.attempt(), now);
        return Optional.of(job);
    }

    @Transactional
    public void retryExpired(long now, int maxAttempts, long baseDelayMillis) {
        var expired = db.query("""
                SELECT id, attempt_count FROM deliveries
                WHERE status = 'SENDING' AND lease_until <= ? ORDER BY lease_until, id LIMIT 100
                """, (row, index) -> new Job(row.getString("id"), null, row.getInt("attempt_count")), now);
        for (Job job : expired) {
            finish(job, false, "LEASE_EXPIRED", null, now, maxAttempts, baseDelayMillis);
        }
    }

    @Transactional
    public void finish(Job job, boolean delivered, String outcome, Integer httpStatus,
                       long now, int maxAttempts, long baseDelayMillis) {
        String status = "DELIVERED";
        long dueAt = 0;
        if (!delivered) {
            status = "FAILED";
            if (job.attempt() < maxAttempts) {
                status = "RETRYING";
                dueAt = now + baseDelayMillis * (1L << (job.attempt() - 1));
            }
        }

        int updated = db.update("""
                UPDATE deliveries SET status = ?, due_at = ?, lease_until = 0
                WHERE id = ? AND attempt_count = ? AND status = 'SENDING'
                """, status, dueAt, job.id(), job.attempt());
        if (updated == 1) {
            db.update("""
                    UPDATE delivery_attempts SET outcome = ?, http_status = ?
                    WHERE delivery_id = ? AND attempt_number = ?
                    """, outcome, httpStatus, job.id(), job.attempt());
        }
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Delivery get(UUID id) {
        String key = id.toString();
        var history = db.query("""
                SELECT attempt_number, started_at, outcome, http_status
                FROM delivery_attempts WHERE delivery_id = ? ORDER BY attempt_number
                """, (row, index) -> new Attempt(row.getInt("attempt_number"),
                Instant.ofEpochMilli(row.getLong("started_at")), row.getString("outcome"),
                row.getObject("http_status", Integer.class)), key);
        return db.query("SELECT status, due_at FROM deliveries WHERE id = ?", (row, index) -> {
            long dueAt = row.getLong("due_at");
            return new Delivery(id, row.getString("status"),
                    dueAt == 0 ? null : Instant.ofEpochMilli(dueAt), history);
        }, key).stream().findFirst().orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Delivery not found"));
    }

    record Job(String id, String payload, int attempt) {}
    record Attempt(int number, Instant startedAt, String outcome, Integer httpStatus) {}
    record Delivery(UUID id, String status, Instant nextAttemptAt, List<Attempt> attempts) {}
}
