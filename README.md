# Trade Booking & Lifecycle Platform

[![CI](https://github.com/priyankurs/trade-booking-lifecycle-platform/actions/workflows/ci.yml/badge.svg)](https://github.com/priyankurs/trade-booking-lifecycle-platform/actions/workflows/ci.yml)

A booking and lifecycle platform for a **structured product** (a worst-of Fixed Coupon Note on BTC/ETH) and a
**cash security** (a secondary-market corporate bond purchase). It covers the path from booking to client
confirmation: trade capture, versioning, amendments, cancellations, fixings, cashflow generation, settlement
instructions and the confirmation, with an audit trail at every step.

It started as a take-home system design exercise where no code was required. This repository implements my
design end to end, with Java 21, Spring Boot 3, PostgreSQL and Kafka, as the exercise suggested.

## The two products behave nothing alike

| | Bond (JPM 5.193% 2037) | FCN, worst-of BTC/ETH |
|---|---|---|
| At booking | Every cashflow is known: purchase consideration 499,149.63 USD, 22 semi-annual coupons of 12,982.50, redemption 500,000 | Only the investment is known. The payout depends on future observations |
| Cashflows | Deterministic schedule, all `PROJECTED` | Purchase leg plus a **conditional** `MATURITY_PAYOUT` placeholder (par case 215,041.10 USDT shown as an indication) |
| What changes them | Time: a daily job actualises flows two days before they're due | **Fixings**: a monthly knock-out ends the note early, and the final fixing pays par or converts into the worst performer |

Most of the design exists so that one code path handles both.

## Architecture

```mermaid
flowchart LR
    subgraph sync["Synchronous (REST, one DB transaction each)"]
        BK[Booking<br/>+ pre-trade checks]
        LC[Lifecycle<br/>amend · cancel · fixing]
    end
    DB[(PostgreSQL<br/>trade · trade_version · terms<br/>lifecycle_event · outbox_event)]
    BK --> DB
    LC --> DB
    DB -->|outbox relay| BUS{{Kafka<br/>or in-process}}
    subgraph async["Asynchronous consumers (idempotent)"]
        CF[Cashflow service]
        ST[Settlement service]
        CN[Confirmation service]
    end
    BUS -->|trade-events| CF
    BUS -->|trade-events| CN
    CF -->|cashflow-events via outbox| BUS
    BUS -->|cashflow-events| ST
    CF & ST & CN --> DB
    OPS[Ops API<br/>exception queue · replay · reports] --> DB
```

- **Booking and lifecycle events are synchronous.** Each request is one transaction that writes the version or
  status change, the `lifecycle_event` row (the audit record) and the `outbox_event` row together.
- **Everything downstream is asynchronous.** Cashflows, settlements and confirmations are derived from events.
  A slow confirmation channel can't make a booking time out.
- **The outbox bridges the two.** An event exists only if the state change committed. The relay publishes it
  afterwards, keyed by trade id so each trade's events stay in order on one Kafka partition.

## Design decisions

**Trades are immutable versions.** An amendment inserts version N+1 that points at N. N becomes `SUPERSEDED`, and
a partial unique index guarantees exactly one `is_latest` row per trade. Cashflows, settlements and confirmations
all hang off `trade_version_id`, so "what were the terms when this settlement was cut?" is one join, not an
audit-table reconstruction.

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> BOOKED: validation + pre-trade checks pass
    DRAFT --> REJECTED: any check fails (still committed, for audit)
    BOOKED --> SUPERSEDED: amendment (new version takes over)
    BOOKED --> CANCELLED: cancellation (in place, no new version)
    BOOKED --> TERMINATED_EARLY: knock-out fixing
    BOOKED --> MATURED: final fixing
```

**Hybrid schema.** Common fields (counterparty, dates, currency, notional, direction) are typed columns on
`trade_version`. Product terms go in extension tables (`fcn_terms` plus `fcn_underlying`, and `bond_terms`) keyed 1:1
on the version. The FCN basket is a table rather than JSON because "every live trade referencing BTC" has to be a
join. JSON is used only where the shape varies and is read as a whole: lifecycle event payloads.

**The event log is the audit trail.** Every booking, amendment (with a field-level diff), cancellation and fixing
is a row in `lifecycle_event`, applied or rejected. A database trigger makes the table append-only. Rejected
attempts are committed too, so the trail shows what was tried, not only what succeeded.
`GET /trades/{id}/history` returns the full lineage.

**Idempotency in three layers.**
1. **API**: `Idempotency-Key` on booking and lifecycle requests, enforced by unique constraints, with a request
   hash so a reused key with a different body is refused. Concurrent duplicates collide on the constraint and the
   loser replays the winner's result.
2. **Domain**: `fixing_observation` is unique on `(version, underlying, date)`. Without a key, a fixing defaults to
   one per trade per date, so a market-data retry can't knock out a note twice.
3. **Consumers**: each delivery records `(consumer, event_id)` in the same transaction as its effects, so
   at-least-once delivery becomes effectively-once processing.

**Failures are stored, retried, then surfaced.** A consumer that keeps failing (for example a missing SSI) is
retried, then parked in `operational_exception` with the event payload. An operator fixes the cause and replays
it. Confirmation generation and delivery are tracked separately, so "failed to generate" and "generated but not
delivered" are different states, each with retries and a final `FAILED`. Monitoring views cover
booked-without-cashflows, unsent confirmations and orphaned cashflows.

### Where the code deliberately differs from my original write-up

- **Worst-of knock-out convention.** My write-up said the note knocks out when *any* name breaches. The standard
  worst-of convention, implemented here, is that it knocks out only when *every* name, the worst performer
  included, is at or above its level. `FixingEvaluatorTest` pins both sides of that.
- **A separate outbox table.** The write-up used `lifecycle_event` as the outbox. Cashflow events (a flow becoming
  ACTUAL) also need publishing, so one `outbox_event` table carries both kinds. The relay is one mechanism, and the
  audit log stays a pure audit log.
- **FCN purchase leg and an indicative payout.** The client's 200,000 USDT investment on the value date is a
  deterministic cashflow. The conditional payout carries the par-case amount plus an `is_conditional` flag, which
  resolves the "overloaded PROJECTED" trade-off I'd flagged.
- **Amendments are refused once money is moving.** Rather than flagging a break afterwards, an amendment is
  rejected synchronously if a settlement for the version is instructed or settled ("cancel and rebook"). A
  cancellation after settlement is still accepted and raises a settlement break for a manual unwind.
- **Re-confirmation on amendment** is implemented: each new version gets its own confirmation, marked `AMENDED`.

## Running it

```bash
docker compose up -d                  # PostgreSQL 16 and Kafka 3.8
mvn verify                            # unit + integration tests against both
mvn spring-boot:run                   # in-process event bus
EVENT_BUS=kafka mvn spring-boot:run   # outbox relay → Kafka → consumers
```

### Walk the FCN through a knock-out

```bash
# 1. book the sample FCN (examples/bond.json is the bond)
curl -s -X POST localhost:8080/trades -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: fcn-001' -d @examples/fcn.json

# 2. monthly observation, both names at or above knock-out → TERMINATED_EARLY
curl -s -X POST localhost:8080/trades/1/fixings -H 'Content-Type: application/json' \
     -d '{"observationDate":"2026-08-12","prices":{"BTC":86000,"ETH":2600}}'

# 3. the early redemption (210,027.40 USDT on 14 Aug) and its pending settlement, linked to the fixing
curl -s localhost:8080/trades/1/history
```

### API

| Method | Path | |
|---|---|---|
| POST | `/trades` | Book (FCN or bond). `Idempotency-Key` required |
| GET | `/trades/{id}` · `/trades/{id}/versions` | Latest version · all versions |
| POST | `/trades/{id}/amendments` | `expectedVersion` for optimistic concurrency (409 if stale) |
| POST | `/trades/{id}/cancellations` | |
| POST | `/trades/{id}/fixings` | FCN observation: knock-out, maturity at par, or conversion |
| GET | `/trades/{id}/history` | Versions, lifecycle events, cashflows, settlements, confirmations |
| PATCH | `/settlements/{id}` | Status from custody: INSTRUCTED → MATCHED → SETTLED, or FAILED |
| GET | `/ops/exceptions` | Open exceptions by category and trade |
| POST | `/ops/exceptions/{id}/retry` | Replay a parked event to the consumer that failed it |
| PUT | `/ops/ssi/{counterparty}` | Maintain standard settlement instructions |
| POST | `/ops/jobs/actualise-cashflows?asOf=` · `/ops/jobs/retry-confirmations` | Run the daily jobs on demand |
| GET | `/ops/reports/{booked-without-cashflows, unsent-confirmations, orphaned-cashflows}` | Monitoring views |

Responses: 201 booked · 200 applied or replayed · 422 rejected by business rules (and stored) · 409 stale version.

## Tests

| Suite | What it proves |
|---|---|
| `CashflowGeneratorTest` | Bond schedule (22 coupons of 12,982.50, first 5 Aug 2026), FCN purchase leg and conditional placeholder (215,041.10) |
| `FixingEvaluatorTest` | One name above KO is not a knock-out. All names is. Par vs conversion at maturity. Worst performer judged relative to initial spot |
| `BookingIT` | One-transaction booking, key replay, key reuse refused, 8 concurrent duplicates book one trade, rejected bookings audited, pre-trade checks |
| `LifecycleIT` | Versioned amendments with diff and re-confirmation, stale version 409, cancellation in place, settlement break, knock-out to settlement, duplicate fixing once, conversion into ETH |
| `EndToEndIT` | Bond from booking to a settled purchase. Replaying every event is a no-op for every consumer |
| `FailureHandlingIT` | Missing SSI → retried → parked → repaired → replayed. Confirmation channel down → retried → sent, or → FAILED and raised |
| `KafkaEventBusIT` | The same flow through a real Kafka broker |

## Project layout

```
src/main/java/io/github/priyankurs/tradeplatform/
  trade/          booking: domain model, validation, idempotent BookingService, repository
  lifecycle/      amendment, cancellation, fixing; FixingEvaluator (pure payoff logic); lifecycle event log
  pretrade/       product eligibility, notional threshold, credit limit
  messaging/      outbox, relay, in-process and Kafka buses, idempotent dispatcher with retry and dead-letter
  cashflow/       CashflowGenerator (pure), consumer, daily actualisation job
  settlement/     one instruction per ACTUAL cashflow, status model, SSI directory
  confirmation/   generation and delivery tracked separately, retries
  ops/            exception queue, replay, monitoring reports, trade history
src/main/resources/db/migration/V1__trade_platform.sql
```

## Scope and simplifications

Out of scope, as in the original brief: frontend, pricing mathematics, position management, and novation, early
termination and autocall (an autocall would be another fixing outcome). The simplifications are pricing (no
external service), business-day calendars (dates are not adjusted), the credit check (raw notionals, with USD and
USDT treated as equal), and the delivery channel (a logging stub behind the `ConfirmationDelivery` port).
Authentication is reduced to an `X-User` header recorded on every lifecycle event.
