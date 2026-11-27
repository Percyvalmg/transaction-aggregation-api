# Problem types

Every error `query-api` and `ingestion-service` return is an RFC 9457 problem details body (`Content-Type: application/problem+json`) whose `type` is `urn:txagg:problem:<code>`. Each code below is listed once. Its `title` and `detail` are fixed per code, the same in both services, and never repeat a value the caller sent. Both services refuse a token the same way: one that `unauthenticated` lists below gets that code; a valid one without a `customer_id` gets `forbidden`.

"Served by" names the services that answer with the code. Each service's `ProblemCode` enum holds exactly the codes whose row names it; each service's `ProblemTypesDocTest` fails when the two differ.

| Code | Status | Served by | Meaning |
|---|---|---|---|
| `bad-request` | 400 | query-api, ingestion-service | The request is malformed in a way no more specific code covers, such as a transaction id in the path that is not a UUID on `query-api`, or a category override body that is missing, not a JSON object, or without a non-blank string `categoryCode`. |
| `invalid-parameter` | 400 | query-api, ingestion-service | A query parameter is malformed or out of range: on `query-api`, `limit` outside 1 to 200 or not a number, a `cursor` the service did not write or one sent with other filters than the page that wrote it, or a filter of `GET /transactions` refused (an unknown `source`, `direction` or `status`, a `categoryCode` or `groupCode` not in the taxonomy, a malformed or empty date or amount, `from` after `to`, `minAmount` above `maxAmount`, a `q` outside 2 to 100 code points or holding a NUL). On the aggregate endpoints (`/aggregates/...`), a missing or malformed `from` or `to`, one outside the years 1 to 9999, `from` after `to`, or a range longer than 366 days counted inclusively; on cash flow and spend by period, also a missing or unknown `granularity` (not `day`, `week` or `month`). When the refused parameter is known, an extra `parameter` member names it, never its value. `ingestion-service` takes no query parameter today, so it answers this code only once one is added. |
| `unsupported-api-version` | 400 | query-api, ingestion-service | The `API-Version` header names a version the API does not serve. Without the header, version 1 is served. |
| `unauthenticated` | 401 | query-api, ingestion-service | No bearer token, or one that is malformed, expired, badly signed, from another issuer or for another audience. |
| `forbidden` | 403 | query-api, ingestion-service | The token is valid but carries no `customer_id` claim holding a UUID; on `ingestion-service` also a customer who is not registered. |
| `not-found` | 404 | query-api, ingestion-service | Nothing is served at the path, including Actuator paths other than the liveness and readiness probes; on `query-api` also a transaction id that is not one of the caller's, whether or not another customer has it; on `ingestion-service` also a sync that is unknown or another customer's. |
| `method-not-allowed` | 405 | query-api, ingestion-service | The path does not support the HTTP method. |
| `not-acceptable` | 406 | query-api, ingestion-service | The resource cannot be returned in any media type the `Accept` header allows. |
| `unsupported-media-type` | 415 | query-api, ingestion-service | The request body has a media type the resource does not accept. |
| `unknown-category` | 422 | query-api | `PUT /transactions/{id}/category` names a `categoryCode` that is not in the taxonomy (`GET /categories`), letter case included; the transaction is unchanged. A missing, empty or non-string `categoryCode`, or a body that is not a JSON object, is `bad-request` instead. |
| `too-many-requests` | 429 | ingestion-service | `POST /syncs` within the cooldown after the caller's last sync ended `COMPLETE` or `PARTIAL`; the `Retry-After` header gives the whole seconds to wait. |
| `service-unavailable` | 503 | query-api, ingestion-service | The service cannot answer now, because its database or the token issuer's key set is out of reach; retry later. |
| `internal-error` | 500 | query-api, ingestion-service | The service failed. Only the exception class is logged; nothing of the cause is in the response. |
