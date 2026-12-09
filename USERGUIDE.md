# Pmitz User Guide

## Overview

**Pmitz** is a subscription- and usage-limit-enforcement solution for multi-tenant applications: it decides whether a user can access a feature and tracks how much of it they've used. It runs as a standalone service behind a language-agnostic REST API, or embedded directly in your application process. **Java is Pmitz's first official client implementation** — its SDK and embeddable library — with support for other languages planned.

- **Recommended Maven Coordinates:** `io.terpomo.pmitz:pmitz-all` — this pulls in `core` + `limits` + `subscriptions`, plus the combined `FeatureUsageTracker` API described below. It's the right starting point for a Local-mode, single-application setup.
- **Version:** 0.9.0
- **Java Version:** 17+
- **License:** Apache 2.0

---

## Introduction

Pmitz answers one question, over and over, cheaply and consistently:

> **"Is this user allowed to do *this* right now?"**

### Two gates: subscription and limit

That question splits into two independent checks, which Pmitz keeps separate on purpose:

| Question | Concept | Answered by |
|---|---|---|
| *Is the user's plan entitled to this feature at all?* | **Subscription** | `SubscriptionVerifier` |
| *Has the user used up their quota for this feature?* | **Limit** | `LimitVerifier` |

```mermaid
flowchart LR
    A["App: can user U\ndo feature F?"] --> B{"SubscriptionVerifier\nEntitled to F?"}
    B -- "no" --> D["NOT_ALLOWED"]
    B -- "yes" --> C{"LimitVerifier\nWithin quota for F?"}
    C -- "no" --> E["LIMIT_EXCEEDED"]
    C -- "yes" --> F["AVAILABLE\n→ perform action\n→ recordFeatureUsage()"]
```

A feature is usable only when both answers are yes. Call the two verifiers separately and combine the results yourself (see [Complete Example](#complete-example)), or get both in one call with `FeatureUsageTracker` (see [Feature Status](#feature-status)).

### The data model

```mermaid
erDiagram
    PRODUCT ||--o{ FEATURE : has
    FEATURE ||--o{ LIMIT : constrained_by
    PRODUCT ||--o{ PLAN : offers
    PLAN ||--o{ FEATURE : includes
    SUBSCRIPTION }o--|| PLAN : "is on"
    USER ||--o| SUBSCRIPTION : holds
```

| Concept | What it is |
|---|---|
| **Product** | What you sell (e.g. `"Library"`) |
| **Feature** | A capability of a Product (e.g. `"Reserving books"`) |
| **Limit** | A quota rule on a Feature (`CountLimit`, `CalendarPeriodRateLimit`, ...) |
| **Plan** | A subset of a Product's Features, offered to subscribers |
| **Subscription** | A user (or `DirectoryGroup`) on a Plan, with a status and expiration |
| **Usage** | The running per-user, per-Feature record of Limit consumption — written by `recordFeatureUsage`/`reduceFeatureUsage`, read by `getLimitsRemainingUnits` |

Limits and Subscriptions are stored independently, in their own repositories and tables — the two-gate flow above is an application-level convention, not a database constraint.

### Local mode vs. Remote mode

`LimitVerifier` and `SubscriptionVerifier` — from Pmitz's Java client — run **Local** by default: in-process, backed directly by your JDBC `DataSource`. **Remote** mode puts the same logic behind a language-agnostic HTTP API instead, so any application, Java or otherwise, can share one source of truth; a future client in another language would offer the same choice:

```mermaid
flowchart TB
    subgraph Local["Local mode — in one JVM"]
        direction LR
        App1["Your App"] -->|"method call"| LV1["LimitVerifier\nSubscriptionVerifier"]
        LV1 -->|JDBC| DB1[("Database")]
    end

    subgraph Remote["Remote mode — shared service"]
        direction LR
        App2["App A (Java)"] -->|"HTTPS + X-Api-Key"| RS["remoteserver\n(Spring Boot)"]
        App3["App B (any language)"] -->|"HTTPS + X-Api-Key"| RS
        RS -->|JDBC| DB2[("Database")]
    end
```

The remote API mirrors the local one method-for-method (`LimitVerifierRemoteClient` ~ `LimitVerifier`, low-level `PmitzClient` ~ `FeatureUsageTracker`), so switching modes later is a construction-time decision, not a rewrite.

| | **Local** | **Remote** |
|---|---|---|
| What runs | `pmitz-all` (or `core`/`limits`/`subscriptions` individually) in your process | `remoteserver` (standalone or embedded via `spring-boot-starter-remoteserver`) + `remoteclient` in each caller |
| Best for | A single application, or a monolith where the whole product lives in one JVM | Multiple services (or polyglot clients) sharing one view of usage and entitlement |
| Network hop | None | HTTPS, authenticated with `X-Api-Key` |
| Failure mode to handle | `RepositoryException` | `RemoteCallException`, `AuthenticationException` |

**Rule of thumb:** start Local; move to Remote only once more than one process must agree on the same usage counters or subscription state.

For internal architecture and sequence diagrams of each mode, see [Local vs Remote Modes](docs/local-vs-remote-modes.md).

The rest of this guide expands on the above in order: **Core Concepts**, **Quick Start**, **Limit**/**Subscription Verification**, **Remote Server**/**Client**, then reference material.

---

## Module Structure

These are the modules of Pmitz's Java client — the first official implementation of the Pmitz solution:

| Module | Purpose |
|--------|---------|
| `core` | Domain models, interfaces, and base abstractions |
| `limits` | Usage limit verification and tracking |
| `subscriptions` | Subscription management and verification |
| `all` | Aggregates core + limits + subscriptions modules |
| `remoteserver` | Standalone Spring Boot REST API server |
| `spring-boot-starter-remoteserver` | Embeddable Spring Boot starter for remote mode |
| `remoteclient` | HTTP client for remote server |
| `usage-sharing` | Optional, off by default: shares anonymous usage counts with the maintainers (see [Usage sharing](#usage-sharing)) |
| `examples` | Sample applications |

---

## Core Concepts

### User Types

Pmitz supports different user abstractions through `UserGrouping`:

| Class | Description |
|-------|-------------|
| `IndividualUser` | Single user entity |
| `DirectoryGroup` | Group of users from organization/directory |
| `Subscription` | User with subscription status, expiration, and product-plan mappings |

### Product & Features

```
Product
├── productId
├── features[]
│   ├── featureId
│   └── limits[]
└── plans[]
    ├── planId
    └── includedFeatures[]
```

### Limit Types

| Type | Description | Example |
|------|-------------|---------|
| `CountLimit` | Simple counter limit | Max 5 books reserved |
| `CalendarPeriodRateLimit` | Calendar-aligned rate limit | 100 API calls per month |

### Feature Status

`FeatureStatus` is the combined result of both gates from the [Introduction](#introduction) — subscription entitlement *and* limit usage — in a single value:

| Status | Meaning |
|--------|---------|
| `NOT_ALLOWED` | `SubscriptionVerifier` rejected the feature; limits are not checked |
| `LIMIT_EXCEEDED` | Entitled, but a `LimitVerifier` quota is exhausted |
| `AVAILABLE` | Entitled and within all limits |

You won't see `FeatureStatus` if you call `LimitVerifier` and `SubscriptionVerifier` separately, as in [Limit Verification](#limit-verification) and [Subscription Verification](#subscription-verification) — those expose booleans (`isWithinLimits`, `isFeatureAllowed`), exceptions (`LimitExceededException`), and, for subscription failures specifically, a `SubscriptionVerifDetail` with its own `errorCause` (`INVALID_SUBSCRIPTION`, `PRODUCT_NOT_ALLOWED`, `FEATURE_NOT_ALLOWED`). `FeatureStatus` is what you get back instead when you run both checks through one call:

- **`FeatureUsageTracker`** (`all` module) — build one with `FeatureUsageTracker.Builder.build(limitVerifier, subscriptionVerifier)`, then call `verifyLimits(...)` or `getUsageInfo(...)`; each returns a `FeatureUsageInfo(FeatureStatus, remainingUsageUnits)`.
- **`PmitzClient`** (remote, low-level) — `verifyLimits(...)` returns the same `FeatureUsageInfo`, computed server-side the same way (see [Low-Level Client](#low-level-client)).

Prefer `FeatureUsageTracker` / `PmitzClient.verifyLimits` when you want one call and one status; call `LimitVerifier` / `SubscriptionVerifier` directly when you need their distinct error detail (e.g. to tell a user *why* they were denied).

---

## Quick Start

### 1. Add Dependencies

**Gradle:**
```groovy
implementation 'io.terpomo.pmitz:pmitz-all:0.9.0'
// Or specific modules:
implementation 'io.terpomo.pmitz:pmitz-core:0.9.0'
implementation 'io.terpomo.pmitz:pmitz-limits:0.9.0'
implementation 'io.terpomo.pmitz:pmitz-subscriptions:0.9.0'
```

### 2. Define Your Product (JSON)

```json
{
  "productId": "Library",
  "features": [
    {
      "featureId": "Reserving books",
      "limits": [
        {
          "type": "CountLimit",
          "id": "Maximum books reserved",
          "count": 5
        }
      ]
    },
    {
      "featureId": "API calls",
      "limits": [
        {
          "type": "CalendarPeriodRateLimit",
          "id": "Monthly API quota",
          "quota": 1000,
          "periodicity": "MONTH"
        }
      ]
    }
  ]
}
```

### 3. Load Product Configuration

```java
InMemoryProductRepository productRepo = new InMemoryProductRepository();
productRepo.load(getClass().getResourceAsStream("/product.json"));
```

---

## Limit Verification

### Building a LimitVerifier

```java
// Basic setup with JDBC storage
LimitVerifier limitVerifier = LimitVerifierBuilder.of(productRepo)
    .withDefaultLimitRuleResolver()
    .withJdbcUsageRepository(dataSource, "dbo", "usage")
    .build();

// With user-specific limit overrides
UserLimitRepository userLimitRepo = UserLimitRepository.builder()
    .jdbcRepository(dataSource, "dbo", "user_limit");

LimitVerifier limitVerifier = LimitVerifierBuilder.of(productRepo)
    .withUserLimitRepository(userLimitRepo)
    .withJdbcUsageRepository(dataSource, "dbo", "usage")
    .build();
```

### Checking Limits

```java
Feature feature = productRepo.getProductById("Library")
    .flatMap(p -> p.getFeature("Reserving books"))
    .orElseThrow();

IndividualUser user = new IndividualUser("user123");

// Check if within limits
boolean withinLimits = limitVerifier.isWithinLimits(feature, user, Map.of("Maximum books reserved", 1L));

// Get remaining units
Map<String, Long> remaining = limitVerifier.getLimitsRemainingUnits(feature, user);
```

### Recording Usage

```java
try {
    // Records usage and throws if limit exceeded
    limitVerifier.recordFeatureUsage(feature, user, Map.of("Maximum books reserved", 1L));
} catch (LimitExceededException e) {
    // Handle limit exceeded
}
```

### Reducing Usage (e.g., when user returns a book)

```java
limitVerifier.reduceFeatureUsage(feature, user, Map.of("Maximum books reserved", 1L));
```

---

## Subscription Verification

### Building a SubscriptionVerifier

```java
SubscriptionVerifier subscriptionVerifier = SubscriptionVerifierBuilder
    .withJdbcSubscriptionRepository(dataSource, "dbo", "subscription", "subscription_plan")
    .withDefaultSubscriptionFeatureManager(productRepo)
    .build();
```

### Verifying Entitlement

```java
Subscription subscription = subscriptionRepo.find("subscription-id").orElseThrow();
Feature feature = productRepo.getFeature("productId", "featureId");

SubscriptionVerifDetail detail = subscriptionVerifier.verifyEntitlement(feature, subscription);

if (detail.isAllowed()) {
    // Feature is allowed
} else {
    // Check detail.getErrorCause() for:
    // - INVALID_SUBSCRIPTION
    // - PRODUCT_NOT_ALLOWED
    // - FEATURE_NOT_ALLOWED
}

// Convenience method
boolean allowed = subscriptionVerifier.isFeatureAllowed(feature, subscription);
```

### Subscription Lifecycle

```java
SubscriptionRepository subscriptionRepo = JDBCSubscriptionRepository.create(
    dataSource, "dbo", "subscription", "subscription_plan");

// Create subscription
subscriptionRepo.create(subscription);

// Lifecycle methods
subscriptionRepo.activate(subscriptionId);
subscriptionRepo.cancel(subscriptionId);
subscriptionRepo.terminate(subscriptionId);
```

---

## Remote Server

### Architecture

Remote mode is available in two server-side forms:

- `spring-boot-starter-remoteserver` embeds the remote REST endpoints, API-key security, and JDBC-backed usage and subscription repositories into your own Spring Boot application.
- `remoteserver` packages that starter as the standalone Pmitz server. This is the Docker deployment target documented in [DOCKER.md](DOCKER.md).

### Standalone Deployment

The standalone `remoteserver` module provides a Spring Boot REST API:

```bash
docker run -e SPRING_PROFILES_ACTIVE=postgresql \
           -e PMITZ_API_KEY=your-api-key \
           -e SPRING_DATASOURCE_URL=jdbc:postgresql://host:5432/db \
           -e SPRING_DATASOURCE_USERNAME=user \
           -e SPRING_DATASOURCE_PASSWORD=pass \
           terpomo/pmitz-remoteserver:0.10.0
```

### API Endpoints

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/products` | Add product configuration |
| DELETE | `/products/{productId}` | Remove product |
| GET | `/{userGroupingType}/{userGroupingId}/usage/{productId}/{featureId}` | Get current usage |
| POST | `/{userGroupingType}/{userGroupingId}/usage/{productId}/{featureId}` | Record usage |
| POST | `/{userGroupingType}/{userGroupingId}/limits-check/{productId}/{featureId}` | Check whether usage would remain within limits |
| GET | `/{userGroupingType}/{userGroupingId}/subscription-check/{productId}/{featureId}` | Check subscription entitlement |
| POST | `/subscriptions` | Create a subscription |
| GET | `/subscriptions/{subscriptionId}` | Load a subscription |
| PATCH | `/subscriptions/{subscriptionId}/status` | Update subscription status |

`userGroupingType` is one of `users`, `subscriptions`, or `directory-groups`, matching the `UserGrouping` subtypes in [Core Concepts](#user-types).

### Authentication

All requests require the `X-Api-Key` header matching the configured `PMITZ_API_KEY`. API-key security is the
currently supported remote-server security mode.

### Remote Server Properties

Default repository objects are stored in the `dbo` schema with these table names:

- `usage`
- `user_limit`
- `subscription`
- `subscription_plan`

Override them with Spring configuration properties if needed:

```properties
pmitz.remoteserver.repository.rdb.schema-name=dbo
pmitz.remoteserver.repository.rdb.user-usage-table-name=usage
pmitz.remoteserver.repository.rdb.user-limit-table-name=user_limit
pmitz.remoteserver.repository.rdb.subscription-table-name=subscription
pmitz.remoteserver.repository.rdb.subscription-plan-table-name=subscription_plan
```

---

## Remote Client

### Using LimitVerifierRemoteClient

```java
// PMITZ_API_KEY or -Dpmitz.api.key must be set before creating the client.
LimitVerifierRemoteClient remoteVerifier = new LimitVerifierRemoteClient("http://localhost:8080");

// Upload product definition
remoteVerifier.uploadProduct(productJsonInputStream);

// Use same API as local LimitVerifier
try {
    remoteVerifier.recordFeatureUsage(feature, user, units);
} catch (RemoteCallException e) {
    // Handle network/server errors
}

// Get remaining units
Map<String, Long> remaining = remoteVerifier.getLimitsRemainingUnits(feature, user);
```

### Low-Level Client

```java
System.setProperty("pmitz.api.key", "your-api-key");

PmitzClient client = new PmitzHttpClient(
    "http://localhost:8080",
    new PmitzApiKeyAuthenticationProvider());

FeatureUsageInfo info = client.verifyLimits(
    new FeatureRef("Library", "Reserving books"),
    new IndividualUser("user123"),
    Map.of("Maximum books reserved", 1L));
```

---

## Database Setup

### Supported Databases

- PostgreSQL (recommended for production)
- MySQL
- SQL Server
- H2 (for testing/development)

### Required Tables

**Usage tracking (`dbo.usage`):**
```sql
CREATE TABLE dbo.usage (
    -- Schema varies by database, see /resources/scripts/repos/sql/
);
```

**User limit overrides (`dbo.user_limit`):**
```sql
CREATE TABLE dbo.user_limit (
    -- Schema varies by database
);
```

**Subscriptions (`dbo.subscription`, `dbo.subscription_plan`):**
```sql
CREATE TABLE dbo.subscription (...);
CREATE TABLE dbo.subscription_plan (...);
```

SQL scripts for each database are available in the module resources under `/scripts/repos/sql/`.

---

## Setting User-Specific Limits

Override default limits for specific users:

```java
UserLimitRepository userLimitRepo = UserLimitRepository.builder()
    .jdbcRepository(dataSource, "dbo", "user_limit");

// Give premium user higher limit
CountLimit premiumLimit = new CountLimit("Maximum books reserved", 20);
userLimitRepo.updateLimitRule(feature, premiumLimit, premiumUser);
```

---

## Exception Handling

| Exception | When Thrown |
|-----------|-------------|
| `LimitExceededException` | Usage recording exceeds limit |
| `FeatureNotAllowedException` | User not entitled to feature |
| `FeatureNotFoundException` | Feature doesn't exist |
| `ConfigurationException` | Configuration problem |
| `RepositoryException` | Database access error |
| `RemoteCallException` | Network/remote server error |
| `AuthenticationException` | API authentication failure |

---

## Complete Example

```java
public class LibrarySystem {

    private final LimitVerifier limitVerifier;
    private final SubscriptionVerifier subscriptionVerifier;
    private final ProductRepository productRepo;

    public LibrarySystem(DataSource dataSource) {
        // Load product configuration
        this.productRepo = new InMemoryProductRepository();
        productRepo.load(getClass().getResourceAsStream("/library-product.json"));

        // Build limit verifier
        this.limitVerifier = LimitVerifierBuilder.of(productRepo)
            .withDefaultLimitRuleResolver()
            .withJdbcUsageRepository(dataSource, "library", "usage")
            .build();

        // Build subscription verifier
        this.subscriptionVerifier = SubscriptionVerifierBuilder
            .withJdbcSubscriptionRepository(dataSource, "library", "subscription", "subscription_plan")
            .withDefaultSubscriptionFeatureManager(productRepo)
            .build();
    }

    public void reserveBook(String userId, String bookId) {
        IndividualUser user = new IndividualUser(userId);
        Feature reservingBooks = productRepo.getFeature("Library", "Reserving books");

        // Check subscription entitlement
        Subscription userSub = getUserSubscription(userId);
        if (!subscriptionVerifier.isFeatureAllowed(reservingBooks, userSub)) {
            throw new RuntimeException("Feature not allowed for your subscription");
        }

        // Record usage (throws if limit exceeded)
        limitVerifier.recordFeatureUsage(reservingBooks, user,
            Map.of("Maximum books reserved", 1L));

        // Proceed with reservation...
    }

    public void returnBook(String userId, String bookId) {
        IndividualUser user = new IndividualUser(userId);
        Feature reservingBooks = productRepo.getFeature("Library", "Reserving books");

        // Reduce usage count
        limitVerifier.reduceFeatureUsage(reservingBooks, user,
            Map.of("Maximum books reserved", 1L));

        // Proceed with return...
    }

    public int getRemainingReservations(String userId) {
        IndividualUser user = new IndividualUser(userId);
        Feature reservingBooks = productRepo.getFeature("Library", "Reserving books");

        Map<String, Long> remaining = limitVerifier.getLimitsRemainingUnits(reservingBooks, user);
        return remaining.get("Maximum books reserved").intValue();
    }
}
```

---

## Builder Reference

### LimitVerifierBuilder

```java
LimitVerifierBuilder.of(productRepository)
    // Limit resolution (pick one):
    .withDefaultLimitRuleResolver()           // Use default limits from product
    .withUserLimitRepository(userLimitRepo)   // Support user-specific overrides
    .withCustomLimitRuleResolver(resolver)    // Custom resolver

    // Usage storage (pick one):
    .withJdbcUsageRepository(dataSource, schema, table)
    .withCustomUsageRepository(usageRepo)

    // Optional:
    .withUserLimitVerificationStrategy(strategy)  // Custom verification logic

    .build();
```

### SubscriptionVerifierBuilder

```java
SubscriptionVerifierBuilder
    // Subscription repository (pick one):
    .withSubscriptionRepository(subscriptionRepo)
    .withJdbcSubscriptionRepository(ds, schema, subTable, planTable)

    // Feature manager (pick one):
    .withDefaultSubscriptionFeatureManager(productRepo)
    .withSubscriptionFeatureManager(customManager)

    .build();
```

---

## Usage sharing

Usage sharing lets whoever runs Pmitz share anonymous usage counts with Terpomo, the maintainers of Pmitz, so that
they can see how many installations exist and which operations are used.

**It is off by default.** Nothing is counted, stored or sent unless you turn it on, and you can turn it off again at
any time.

### What is sent

When usage sharing is on, Pmitz sends one small report per hour (the interval is configurable). This is a complete
report:

```json
{
  "schema": 1,
  "installationId": "5d7c1c1e-0f5b-4f0e-9b1a-3c2d4e5f6a7b",
  "replicaId": "36e5776c-8b16-4ea6-836b-5e4a88a17a64",
  "sequence": 1,
  "windowStart": "2026-12-09T10:00:00Z",
  "windowEnd": "2026-12-09T11:00:00Z",
  "product": { "name": "pmitz-remoteserver", "version": "0.10.0" },
  "deployment": "docker",
  "runtime": { "java": "17", "os": "Linux" },
  "link": null,
  "workspace": null,
  "account": null,
  "state": { "products": 3, "features": 12, "plans": 7, "subscriptions": 120 },
  "counts": {
    "entitlement_check.allowed": 100, "entitlement_check.denied": 3,
    "limit_check.within": 40, "limit_check.exceeded": 2,
    "usage_recorded.ok": 55, "usage_recorded.limit_exceeded": 1,
    "usage_reduced.ok": 2, "usage_read.ok": 30,
    "product_created.ok": 1,
    "subscription_created.ok": 4, "subscription_status_changed.ok": 1
  }
}
```

| Field | Meaning |
|---|---|
| `installationId` | A random UUID created once for the installation (see [Installation ID](#installation-id-and-replicas)) |
| `replicaId` | A random UUID created each time a Pmitz process starts |
| `sequence` | Report number of that process, starting at 1. A report that is sent again keeps its number, so the receiver can ignore duplicates |
| `windowStart`, `windowEnd` | The period the counts cover (UTC) |
| `product` | `pmitz-remoteserver` or `pmitz-embedded`, and the Pmitz version |
| `deployment` | `docker` (the published image), `server` (the remote server run another way) or `embedded` (the libraries inside your application) |
| `runtime` | The Java feature version and the operating system name |
| `link`, `workspace`, `account` | Optional labels that **you** type; `null` when you set nothing |
| `state` | Current number of products, features, plans and subscriptions. A number that cannot be read cheaply is left out |
| `counts` | How many times each operation ended with each outcome since the previous report. Counters at zero are left out |

The possible counters are: `entitlement_check.allowed`, `entitlement_check.denied`, `entitlement_check.error`,
`limit_check.within`, `limit_check.exceeded`, `limit_check.not_allowed`, `limit_check.error`, `usage_recorded.ok`,
`usage_recorded.limit_exceeded`, `usage_recorded.error`, `usage_reduced.ok`, `usage_reduced.error`, `usage_read.ok`,
`usage_read.error`, `product_created.ok`, `product_created.error`, `product_removed.ok`, `subscription_created.ok`,
`subscription_created.error` and `subscription_status_changed.ok`.

### What is never sent

No customer data. A report never contains subscription IDs, user IDs, group IDs, product IDs, feature IDs, plan
names, limit names, API keys, URLs, host names, IP addresses or MAC addresses. The installation ID is random; it is
not derived from anything on your machine. The list of counters is fixed in the code, so an identifier of your
application cannot become a counter name.

### Turn it on: Docker

Set one environment variable on the `pmitz` container:

```bash
docker run -d \
  -e PMITZ_USAGE_SHARING_ENABLED=true \
  ... \
  terpomo/pmitz-remoteserver:0.10.0
```

With the root `docker-compose.yml`, put `PMITZ_USAGE_SHARING_ENABLED=true` in your `.env` file. At start-up the
server logs one line that says whether usage sharing is on or off, what it sends, where, and how to change it.

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `pmitz.usage-sharing.enabled` | `PMITZ_USAGE_SHARING_ENABLED` | `false` | Turns usage sharing on |
| `pmitz.usage-sharing.endpoint` | `PMITZ_USAGE_SHARING_ENDPOINT` | `https://pmitz-usage.web.app/usage/v1/reports` | Where reports are posted. `none` sends nothing over the network |
| `pmitz.usage-sharing.interval` | `PMITZ_USAGE_SHARING_INTERVAL` | `1h` | Time between two reports (one minute at least) |
| `pmitz.usage-sharing.export-file` | `PMITZ_USAGE_SHARING_EXPORT_FILE` | none | File to which every report is appended |
| `pmitz.usage-sharing.installation-id` | `PMITZ_USAGE_SHARING_INSTALLATION_ID` | none | An installation ID (a UUID) that you choose yourself |
| `pmitz.usage-sharing.installation-id-file` | `PMITZ_USAGE_SHARING_INSTALLATION_ID_FILE` | none | File that keeps the installation ID, instead of the database |
| `pmitz.usage-sharing.link` | `PMITZ_USAGE_SHARING_LINK` | none | Sandbox ID to link this installation to |
| `pmitz.usage-sharing.workspace` | `PMITZ_USAGE_SHARING_WORKSPACE` | none | Free-text label for this installation |
| `pmitz.usage-sharing.account` | `PMITZ_USAGE_SHARING_ACCOUNT` | none | Free-text account name, for example a GitHub login |

The same properties work when you embed `spring-boot-starter-remoteserver` in your own Spring Boot application.

### Turn it on: embedded Java

Add the `pmitz-usage-sharing` module next to `pmitz-all`:

```groovy
implementation 'io.terpomo.pmitz:pmitz-all:0.10.0'
implementation 'io.terpomo.pmitz:pmitz-usage-sharing:0.10.0'
```

Build one `UsageSharing` instance for the application, then wrap the Pmitz objects you already build with
`UsageCounting`. The wrapped objects behave exactly like the originals and add one to a counter per call.

```java
UsageSharing usageSharing = UsageSharing.builder()
    .enabled(true)                      // off unless you call this
    .dataSource(dataSource, "dbo")      // keeps the installation ID next to the Pmitz tables
    .workspace("checkout team")         // optional
    .build()
    .start();

UsageCounting counting = UsageCounting.of(usageSharing);

ProductRepository products = counting.count(productRepo);
LimitVerifier limitVerifier = counting.count(LimitVerifierBuilder.of(products)
    .withDefaultLimitRuleResolver()
    .withJdbcUsageRepository(dataSource, "dbo", "usage")
    .build());
SubscriptionRepository subscriptions = counting.count(subscriptionRepo);
SubscriptionVerifier subscriptionVerifier = counting.count(SubscriptionVerifierBuilder
    .withSubscriptionRepository(subscriptions)
    .withDefaultSubscriptionFeatureManager(products)
    .build());
FeatureUsageTracker tracker = counting.count(
    FeatureUsageTracker.Builder.build(limitVerifier, subscriptionVerifier));
```

You may wrap everything: when a wrapped `FeatureUsageTracker` calls a wrapped verifier, only the call your application
made is counted. Wrapping a `ProductRepository` also reports the number of products, features and plans. To report
the number of subscriptions, register how to read it:
`usageSharing.registerState(UsageState.SUBSCRIPTIONS, () -> countMySubscriptions())`.

The builder has the same settings as the server: `endpoint`, `interval`, `exportFile`, `installationId`,
`installationIdFile`, `link`, `workspace` and `account`. Reports are sent from one background daemon thread; a network
problem never reaches your code and is logged once as a warning, then at debug level. Call `usageSharing.close()` when
the application stops (a JVM shutdown hook does it otherwise) to send what was counted since the last report.

If you do not build a `UsageSharing` instance, or build it without `enabled(true)`, nothing changes for your
application: `UsageCounting` returns the objects you give it, unwrapped.

### Installation ID and replicas

The installation ID is a random UUID. Pmitz looks for it in this order and uses the first place you configured:

1. `installation-id`: the ID you set yourself.
2. `installation-id-file`: a file. Pmitz creates it with a random UUID when it is missing. Replicas that share the
   file (a shared volume) share the ID.
3. The database: a table with one row, `usage_sharing_installation`, in the schema of the other Pmitz tables. Pmitz
   creates the table when it is missing (the remote server also creates it with its database migrations). This is
   what the remote server uses unless you set one of the two settings above.

All replicas that use the same database report the same installation ID, also when they start at the same moment:
the row has a fixed key, so the database keeps the ID of one replica and the others read it. The ID survives restarts
as long as the database (or the file) does. Each process adds its own `replicaId`, so the number of replicas can be
seen without counting an installation twice.

An application without a database, without a file and without an explicit ID has nowhere to keep the ID. Usage
sharing then logs a warning and stays off.

### Isolated networks: export to a file

Set `export-file` and every report is also appended to that file as one line of JSON, the same JSON that is posted.
Set `endpoint` to `none` to write the file only:

```bash
-e PMITZ_USAGE_SHARING_ENABLED=true \
-e PMITZ_USAGE_SHARING_ENDPOINT=none \
-e PMITZ_USAGE_SHARING_EXPORT_FILE=/app/usage/pmitz-usage.jsonl \
-v pmitz_usage:/app/usage
```

You can read the file, check what it contains, and send it to <contact@terpomosoft.com> by hand whenever you like.
The directory must be writable by the `pmitz` user of the container.

### Link an installation to a sandbox, a workspace or an account

These three labels are optional and are sent exactly as you type them:

- `link`: the ID of a Pmitz sandbox you used before installing. It is the 12-character part of the sandbox's REST
  address: for `https://pmitz-mcp.web.app/sandbox/abc123def456` the ID is `abc123def456`.
- `workspace`: any label that tells your installations apart, for example `staging` or `checkout team`.
- `account`: an account name, for example your GitHub login, if you want the maintainers to know who you are.

```bash
-e PMITZ_USAGE_SHARING_LINK=abc123def456 \
-e PMITZ_USAGE_SHARING_WORKSPACE=staging \
-e PMITZ_USAGE_SHARING_ACCOUNT=octocat
```

### Turn it off

Remove `PMITZ_USAGE_SHARING_ENABLED` or set it to `false` (`pmitz.usage-sharing.enabled=false`) and restart. In
embedded Java, remove `enabled(true)` or pass `false`. Nothing is sent from then on. You may also drop the
`usage_sharing_installation` table or delete the installation ID file; a new random ID is created if you turn usage
sharing on again.

### Delivery details

A report that cannot be delivered is kept in memory and sent again with the next one, with the same `replicaId` and
`sequence`. At most 168 undelivered reports are kept; beyond that the oldest are dropped. A report the receiver
refuses (an HTTP 4xx answer other than 408 and 429) is dropped. Undelivered reports are lost when the process stops,
unless an export file is configured.

---

## Additional Resources

- [README.md](README.md) - Project overview and quick start
- [Local vs Remote Modes](docs/local-vs-remote-modes.md) - Architecture and sequence diagrams for each mode
- [DOCKER.md](DOCKER.md) - Docker deployment instructions
- [CONTRIBUTING.md](CONTRIBUTING.md) - Contribution guidelines
- [CODE_STYLE.md](CODE_STYLE.md) - Code style guidelines
- [Examples module](examples/) - Sample applications with working code
