CREATE TABLE IF NOT EXISTS deliveries (
    id VARCHAR(36) PRIMARY KEY,
    payload TEXT NOT NULL,
    status VARCHAR(12) NOT NULL,
    attempt_count INT NOT NULL,
    due_at BIGINT NOT NULL,
    lease_until BIGINT NOT NULL,
    INDEX deliveries_due (status, due_at),
    INDEX deliveries_lease (status, lease_until)
);

CREATE TABLE IF NOT EXISTS delivery_attempts (
    delivery_id VARCHAR(36) NOT NULL,
    attempt_number INT NOT NULL,
    started_at BIGINT NOT NULL,
    outcome VARCHAR(24) NOT NULL,
    http_status INT,
    PRIMARY KEY (delivery_id, attempt_number),
    FOREIGN KEY (delivery_id) REFERENCES deliveries(id)
);
