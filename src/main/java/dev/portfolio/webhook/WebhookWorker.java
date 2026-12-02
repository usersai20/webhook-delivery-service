package dev.portfolio.webhook;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class WebhookWorker {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final long LEASE_MILLIS = 30_000;

    private final DeliveryStore store;
    private final Clock clock;
    private final URI destination;
    private final int maxAttempts;
    private final long baseDelayMillis;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();

    WebhookWorker(DeliveryStore store, Clock clock,
                  @Value("${webhook.destination:http://127.0.0.1:9090/webhook}") URI destination,
                  @Value("${webhook.max-attempts:5}") int maxAttempts,
                  @Value("${webhook.base-delay-ms:1000}") long baseDelayMillis) {
        if (destination.getHost() == null || destination.getUserInfo() != null
                || !("http".equalsIgnoreCase(destination.getScheme())
                || "https".equalsIgnoreCase(destination.getScheme()))) {
            throw new IllegalArgumentException("Configure an HTTP(S) webhook URI without credentials");
        }
        if (maxAttempts < 1 || maxAttempts > 10 || baseDelayMillis < 1 || baseDelayMillis > 600_000) {
            throw new IllegalArgumentException("Invalid retry settings");
        }
        this.store = store;
        this.clock = clock;
        this.destination = destination;
        this.maxAttempts = maxAttempts;
        this.baseDelayMillis = baseDelayMillis;
    }

    @Scheduled(fixedDelayString = "${webhook.poll-ms:250}")
    public void poll() {
        store.retryExpired(clock.millis(), maxAttempts, baseDelayMillis);
        store.claim(clock.millis(), LEASE_MILLIS).ifPresent(this::deliver);
    }

    private void deliver(DeliveryStore.Job job) {
        HttpRequest request = HttpRequest.newBuilder(destination)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("X-Event-Id", job.id())
                .POST(HttpRequest.BodyPublishers.ofString(job.payload()))
                .build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            boolean delivered = status >= 200 && status < 300;
            store.finish(job, delivered, delivered ? "DELIVERED" : "HTTP_ERROR",
                    status, clock.millis(), maxAttempts, baseDelayMillis);
        } catch (IOException e) {
            store.finish(job, false, "NETWORK_ERROR", null, clock.millis(), maxAttempts, baseDelayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
