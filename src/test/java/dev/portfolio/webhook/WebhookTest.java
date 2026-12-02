package dev.portfolio.webhook;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:webhook-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "webhook.poll-ms=3600000"
})
class WebhookTest {
    @Autowired DeliveryStore store;

    @Test
    void failedDeliveryRetriesAfterBackoffWithTheSameEventId() throws Exception {
        var receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var eventIds = new CopyOnWriteArrayList<String>();
        receiver.createContext("/webhook", request -> {
            try (request) {
                eventIds.add(request.getRequestHeaders().getFirst("X-Event-Id"));
                request.getRequestBody().readAllBytes();
                request.sendResponseHeaders(eventIds.size() == 1 ? 503 : 204, -1);
            }
        });
        receiver.start();
        try {
            var clock = mock(Clock.class);
            var time = new AtomicLong(1000);
            when(clock.millis()).thenAnswer(call -> time.get());
            var destination = URI.create("http://127.0.0.1:" + receiver.getAddress().getPort() + "/webhook");
            var worker = new WebhookWorker(store, clock, destination, 3, 1000);
            var id = store.enqueue("{\"type\":\"order.created\"}", time.get());

            worker.poll();
            var retry = store.get(id);
            assertThat(retry.status()).isEqualTo("RETRYING");
            assertThat(retry.nextAttemptAt().toEpochMilli()).isEqualTo(2000);
            time.set(1999);
            worker.poll();
            assertThat(eventIds).hasSize(1);

            time.set(2000);
            worker.poll();
            var delivered = store.get(id);
            assertThat(delivered.status()).isEqualTo("DELIVERED");
            assertThat(delivered.attempts()).extracting(DeliveryStore.Attempt::httpStatus)
                    .containsExactlyElementsOf(List.of(503, 204));
            assertThat(eventIds).containsExactly(id.toString(), id.toString());
        } finally {
            receiver.stop(0);
        }
    }

    @Test
    void expiredClaimIsRecoveredAndStaleWorkerCannotCompleteIt() {
        var id = store.enqueue("{}", 100);
        var stale = store.claim(100, 100).orElseThrow();
        store.retryExpired(200, 2, 50);
        assertThat(store.claim(249, 100)).isEmpty();
        var retry = store.claim(250, 100).orElseThrow();

        store.finish(stale, true, "DELIVERED", 200, 260, 2, 50);
        assertThat(store.get(id).status()).isEqualTo("SENDING");
        store.finish(retry, false, "HTTP_ERROR", 503, 270, 2, 50);
        var failed = store.get(id);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.attempts()).extracting(DeliveryStore.Attempt::outcome)
                .containsExactly("LEASE_EXPIRED", "HTTP_ERROR");
    }
}
