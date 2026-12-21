# Payment Gateway

A Java 17 / Spring Boot API that validates payment requests, forwards valid card
payments to the supplied bank simulator, and stores successful bank responses in
an in-memory repository for later retrieval.

## Run locally

Start the bank simulator:

```shell
docker-compose up
```

In another terminal, start the gateway:

```shell
./gradlew bootRun
```

The gateway listens on `http://localhost:8090`. OpenAPI documentation is
available at `http://localhost:8090/swagger-ui/index.html`.

## API

### Create a payment

`POST /payments`

```json
{
  "card_number": "2222405343248877",
  "expiry_month": 4,
  "expiry_year": 2027,
  "currency": "GBP",
  "amount": 100,
  "cvv": "012"
}
```

Card number and CVV are strings to preserve leading zeroes. The amount is an
integer in the currency's minor unit (for example, `100` is £1.00).

A payment accepted by the bank returns `201 Created`, a `Location` header, and
the payment details:

```json
{
  "id": "a UUID",
  "status": "Authorized",
  "cardNumberLastFour": "8877",
  "expiryMonth": 4,
  "expiryYear": 2027,
  "currency": "GBP",
  "amount": 100
}
```

The status is `Authorized` or `Declined`, based on the bank's response. Invalid
requests return `400 Bad Request` with status `Rejected` and an `errors` list.
If the bank is unavailable or responds unexpectedly, the API returns
`502 Bad Gateway`; it does not create or store a payment in that case.

Validation rules: card number must contain 14–19 digits; expiry must be in the
current or a future month; currency must be one of `GBP`, `USD`, or `EUR`;
amount must be a positive integer; and CVV must contain 3–4 digits.

### Retrieve a payment

`GET /payments/{id}`

Returns the stored payment details, including the UUID, status, last four card
digits, expiry, currency, and amount. An unknown UUID returns `404 Not Found`.

## Design and assumptions

- The gateway validates requests before making a bank call. Rejected requests
  are not forwarded or persisted.
- An expiry date is valid through the end of its expiry month.
- `GBP`, `USD`, and `EUR` are the supported currencies for this exercise.
- Amounts must be greater than zero.
- A bank 4xx/5xx response, transport error, or unusable response is treated as
  an indeterminate processor failure and returned as `502`; no payment is
  stored because the gateway cannot safely infer the outcome.
- Only the last four card digits are stored or returned. The full card number
  and CVV are not persisted or logged. The bank authorization code is retained
  in the internal payment record but is not exposed by the API.
- The in-memory repository is thread-safe but does not survive process restarts.
- Merchant authentication, idempotency, durable storage, and production PCI
  controls are outside the scope of this exercise.

## Tests

Install JDK 17 so Gradle can find it for the project's Java toolchain.

Run the unit and controller test suite with:

```shell
./gradlew test
```

The tests do not require Docker; the bank client uses a mock HTTP server.

Generate a JaCoCo line and branch coverage report with `./gradlew jacocoTestReport`.
The HTML report is at `build/reports/jacoco/test/html/index.html` and the XML
report is at `build/reports/jacoco/test/jacocoTestReport.xml`.
