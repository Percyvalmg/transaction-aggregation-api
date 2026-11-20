# Problem types

Every error `query-api` returns is an RFC 9457 problem details body (`Content-Type: application/problem+json`) whose `type` is `urn:txagg:problem:<code>`. Each code below is listed once. Its `title` and `detail` are fixed per code and never repeat a value the caller sent.

The list is the `ProblemCode` enum of `query-api`; `ProblemTypesDocTest` fails when the two differ.

| Code | Status | Meaning |
|---|---|---|
| `bad-request` | 400 | The request is malformed in a way no more specific code covers, such as a transaction id in the path that is not a UUID. |
| `invalid-parameter` | 400 | A query parameter is malformed or out of range: `limit` outside 1 to 200 or not a number, a `cursor` the service did not write or one sent with other filters than the page that wrote it, or a filter of `GET /transactions` refused (an unknown `source`, `direction` or `status`, a `categoryCode` or `groupCode` not in the taxonomy, a malformed or empty date or amount, `from` after `to`, `minAmount` above `maxAmount`). When the refused parameter is known, an extra `parameter` member names it, never its value. |
| `unsupported-api-version` | 400 | The `API-Version` header names a version the API does not serve. Without the header, version 1 is served. |
| `unauthenticated` | 401 | No bearer token, or one that is malformed, expired, badly signed, from another issuer or for another audience. |
| `forbidden` | 403 | The token is valid but carries no `customer_id` claim holding a UUID. |
| `not-found` | 404 | Nothing is served at the path, including Actuator paths other than the liveness and readiness probes, and a transaction id that is not one of the caller's, whether or not another customer has it. |
| `method-not-allowed` | 405 | The path does not support the HTTP method. |
| `not-acceptable` | 406 | The resource cannot be returned in any media type the `Accept` header allows. |
| `unsupported-media-type` | 415 | The request body has a media type the resource does not accept. |
| `service-unavailable` | 503 | The service cannot answer now, because its database or the token issuer's key set is out of reach; retry later. |
| `internal-error` | 500 | The service failed. Only the exception class is logged; nothing of the cause is in the response. |
