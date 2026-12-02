package dev.portfolio.webhook;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class DeliveryController {
    private final DeliveryStore store;
    private final Clock clock;

    DeliveryController(DeliveryStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    @PostMapping("/events")
    ResponseEntity<AcceptedEvent> enqueue(@RequestBody JsonNode event) {
        if (!event.isObject()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected a JSON object");
        }
        String payload = event.toString();
        if (payload.getBytes(StandardCharsets.UTF_8).length > 32_000) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        UUID id = store.enqueue(payload, clock.millis());
        return ResponseEntity.accepted().location(URI.create("/deliveries/" + id))
                .body(new AcceptedEvent(id));
    }

    @GetMapping("/deliveries/{id}")
    DeliveryStore.Delivery get(@PathVariable UUID id) {
        return store.get(id);
    }

    record AcceptedEvent(UUID id) {}
}
