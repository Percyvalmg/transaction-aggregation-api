# 0008. Avro events with Apicurio Registry

- Status: accepted
- Date: 2026-11-16

## Context

Events are the only contract between the services, so their schema must be explicit and checked for compatibility. The brief calls for Avro with a schema registry.

## Decision

Events are Avro `SpecificRecord` classes generated from schemas in the `contracts` module, serialised with the Apicurio serializer and registered in Apicurio Registry 3.3.4 with a global `BACKWARD` compatibility rule. Money uses Avro's decimal logical type. A breaking change means a new versioned topic.

Tested: spikes on 2026-11-16 showed the registry refusing an incompatible schema once the rule was set, and a `BigDecimal` amount surviving the round trip through the registry on Spring Boot 4.1.2.

## Alternatives considered

| Alternative | Assessment |
|---|---|
| Confluent Schema Registry and serializer | The most widely used option. Rejected because its serializer is not on Maven Central and it was not tested here; Apicurio was. |
| Versioned JSON | Simplest to read and debug. Kept only as a fallback in case Avro proved unworkable; the spike showed that Avro works. |

## Consequences

- Avro 1.12 refuses generated classes unless their package is listed in `org.apache.avro.SERIALIZABLE_PACKAGES`, so every service and test sets it.
- Cost: the registry is one more container, and it enforces compatibility only when the rule is configured.
