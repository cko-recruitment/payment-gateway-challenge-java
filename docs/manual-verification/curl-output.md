# Manual Curl Verification

Environment: Gateway running in Docker (`make docker-up`), Bank Simulator in Docker.
All PCI data (PAN/CVV) is stripped from responses.

## 1. Health Check
```http
HTTP/1.1 200 
{"status":"UP"}
```

## 2. AUTHORIZED (Odd suffix 4291)
```json
{
  "id": "9a553978-34e2-4be2-8d86-b3449ac4ebbc",
  "status": "AUTHORIZED",
  "gatewayErrorCode": null,
  "retryable": false,
  "cardNumberLastFour": "4291",
  "authorizationCode": "60b13f92-0c09-4490-85cd-9f502d304cca"
}
```

## 3. DECLINED (Even suffix 4242)
```json
{
  "id": "ee859d69-14db-4388-b9ff-91847d457c60",
  "status": "DECLINED",
  "cardNumberLastFour": "4242",
  "authorizationCode": null
}
```

## 4. UNKNOWN (Zero suffix 4200)
```http
HTTP/1.1 503 
{"type":"urn:gateway:error:processor-unavailable","title":"Service Unavailable","gatewayErrorCode":"PROCESSOR_UNCERTAIN","retryable":true}
```

## 5. REJECTED (Missing source)
```http
HTTP/1.1 400 
{"type":"urn:gateway:error:invalid-request","title":"Bad Request","gatewayErrorCode":"INVALID_REQUEST","retryable":false}
```

## 6. Idempotency Replay (Same key, same body)
- **1st Request ID**: `d846e81d-6fab-4dcd-8272-a886bef6b2f2`
- **2nd Request ID**: `d846e81d-6fab-4dcd-8272-a886bef6b2f2` (Identical, no double charge)