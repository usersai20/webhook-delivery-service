# Webhook Delivery Service

A Java 21 and Spring Boot service that accepts JSON events, queues them in a database, and delivers them by HTTP in the background. A delivery status endpoint shows each attempt. The local database is persistent H2, with an optional MySQL 8 configuration.

## Run locally

Install Java 21, Maven, and Python 3 for the demo receiver. Run:

```sh
mvn test
mvn spring-boot:run
```

In another terminal, from the same project directory:

```sh
python3 demo/receiver.py
```

Submit an event:

```sh
curl -i http://localhost:8081/events \
  -H 'Content-Type: application/json' \
  -d '{"type":"order.created","orderId":"123"}'
```

The response is HTTP 202. Copy its `Location` path or the ID from the response body:

```sh
curl -sS http://localhost:8081/deliveries/EVENT_ID
```

The receiver intentionally sends HTTP 503 on the first attempt for each event and HTTP 204 on the next. The status endpoint should eventually show `DELIVERED` and both attempts.

## Delivery behavior

- The worker claims a due delivery and records the attempt in one transaction. It makes the network request after committing the claim.
- A 2xx response marks delivery successful. Other HTTP responses and network errors trigger retries. The default delays are 1, 2, 4, and 8 seconds, for up to five attempts.
- An expired claim is eligible for recovery. The attempt number prevents a stale worker from updating a newer attempt.
- Every attempt carries the same `X-Event-Id`. A receiver can deduplicate it if a delivery is repeated after an ambiguous failure. Sending the same payload to `POST /events` twice creates two events.
- The destination is configured by the operator with `WEBHOOK_DESTINATION`. Its default is `http://127.0.0.1:9090/webhook`. The API is intended for local demonstrations.

The test suite exercises a real local HTTP receiver that returns 503 and then 204, retry timing, stable event IDs, and recovery after a worker claim expires.

## Optional MySQL configuration

Create an empty MySQL 8 database named `webhooks` and provide these environment variables:

```sh
export SPRING_DATASOURCE_URL='jdbc:mysql://localhost:3306/webhooks'
export SPRING_DATASOURCE_USERNAME='your-db-user'
export SPRING_DATASOURCE_PASSWORD='your-db-password'
```
