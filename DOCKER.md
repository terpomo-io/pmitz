# Pmitz Docker Setup

Docker support in this repository targets the standalone `pmitz-remoteserver` application. The reusable
server-side remote-mode implementation lives in `pmitz-spring-boot-starter-remoteserver`; the Docker image packages
the standalone server built on top of that starter.

## Quick Start: Standalone Remote Server with PostgreSQL

The root [docker-compose.yml](docker-compose.yml) is the default Docker path for running the published Pmitz remote
server image with PostgreSQL.

```bash
docker compose up -d

# If PMITZ_API_KEY was not set, the container generates one at startup.
docker compose logs pmitz | grep "Generated API Key"
```

This compose file:

- pulls `terpomo/pmitz-remoteserver:0.10.0`
- starts PostgreSQL alongside the server
- activates the `postgresql` Spring profile
- reads `PMITZ_API_KEY`, `POSTGRES_DB`, `POSTGRES_USER`, and `POSTGRES_PASSWORD` from your shell or `.env` file
- leaves [usage sharing](#usage-sharing) off unless `PMITZ_USAGE_SHARING_ENABLED=true` is set

## Run Against an Existing PostgreSQL Database

Use this when PostgreSQL is already managed outside Docker:

```bash
docker run -d \
  -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=postgresql \
  -e PMITZ_API_KEY=my-secure-api-key \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://your-db-host:5432/pmitz \
  -e SPRING_DATASOURCE_USERNAME=pmitz \
  -e SPRING_DATASOURCE_PASSWORD=your-db-password \
  terpomo/pmitz-remoteserver:0.10.0
```

The same release is also available from GHCR as `ghcr.io/terpomo-io/pmitz-remoteserver:0.10.0`.

## Build a Local Image from Source

Use this when you are changing the standalone server or Docker packaging locally:

```bash
docker build -t pmitz-local:dev .

docker run -d \
  -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=postgresql \
  -e PMITZ_API_KEY=my-secure-api-key \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://your-db-host:5432/pmitz \
  -e SPRING_DATASOURCE_USERNAME=pmitz \
  -e SPRING_DATASOURCE_PASSWORD=your-db-password \
  pmitz-local:dev
```

## Configuration

Required environment variables for the standalone server:

- `SPRING_DATASOURCE_URL`
- `SPRING_DATASOURCE_USERNAME`
- `SPRING_DATASOURCE_PASSWORD`

Recommended environment variables:

- `SPRING_PROFILES_ACTIVE=postgresql`
- `PMITZ_API_KEY`

Optional repository table overrides:

- `PMITZ_REMOTESERVER_REPOSITORY_RDB_SCHEMA_NAME`
- `PMITZ_REMOTESERVER_REPOSITORY_RDB_USER_USAGE_TABLE_NAME`
- `PMITZ_REMOTESERVER_REPOSITORY_RDB_USER_LIMIT_TABLE_NAME`
- `PMITZ_REMOTESERVER_REPOSITORY_RDB_SUBSCRIPTION_TABLE_NAME`
- `PMITZ_REMOTESERVER_REPOSITORY_RDB_SUBSCRIPTION_PLAN_TABLE_NAME`

Example `.env` file for the root compose setup:

```bash
cat > .env <<'EOF'
PMITZ_API_KEY=my-secure-api-key
POSTGRES_DB=pmitz
POSTGRES_USER=pmitz
POSTGRES_PASSWORD=my-secure-db-password
EOF

docker compose up -d
```

## Usage sharing

Usage sharing lets you share anonymous usage counts with Terpomo, the maintainers of Pmitz. **It is off by default**:
the server sends nothing unless you turn it on.

Turn it on with one environment variable:

```bash
# docker run
-e PMITZ_USAGE_SHARING_ENABLED=true

# docker compose: in your .env file
PMITZ_USAGE_SHARING_ENABLED=true
```

When it is on, the server posts one small report per hour to `https://pmitz-usage.web.app/usage/v1/reports`:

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

It contains counts of operations, the Pmitz and Java versions, the operating system name, a random installation ID,
a random ID per container start, and the optional labels you set. It never contains customer data: no subscription,
user, group, product or feature IDs, no plan or limit names, no API keys, no URLs, no host names.

At start-up the server logs one line that says whether usage sharing is on or off, what it sends, where, and how to
change it.

| Environment variable | Default | Meaning |
|---|---|---|
| `PMITZ_USAGE_SHARING_ENABLED` | `false` | Turns usage sharing on |
| `PMITZ_USAGE_SHARING_ENDPOINT` | `https://pmitz-usage.web.app/usage/v1/reports` | Where reports are posted. `none` sends nothing over the network |
| `PMITZ_USAGE_SHARING_INTERVAL` | `1h` | Time between two reports (one minute at least) |
| `PMITZ_USAGE_SHARING_EXPORT_FILE` | none | File to which every report is appended as one line of JSON |
| `PMITZ_USAGE_SHARING_INSTALLATION_ID` | none | An installation ID (a UUID) that you choose yourself |
| `PMITZ_USAGE_SHARING_INSTALLATION_ID_FILE` | none | File that keeps the installation ID, instead of the database |
| `PMITZ_USAGE_SHARING_LINK` | none | ID of a Pmitz sandbox to link this installation to |
| `PMITZ_USAGE_SHARING_WORKSPACE` | none | Free-text label for this installation |
| `PMITZ_USAGE_SHARING_ACCOUNT` | none | Free-text account name, for example a GitHub login |

**Several replicas.** The installation ID is a random UUID kept in the one-row table `dbo.usage_sharing_installation`
of the server's database, so all containers that use the same database report the same installation, also when they
start together, and the ID survives restarts.

**Isolated networks.** Write the reports to a file instead of sending them, then send the file by hand when you want:

```bash
docker run -d \
  -e PMITZ_USAGE_SHARING_ENABLED=true \
  -e PMITZ_USAGE_SHARING_ENDPOINT=none \
  -e PMITZ_USAGE_SHARING_EXPORT_FILE=/app/usage/pmitz-usage.jsonl \
  -v pmitz_usage:/app/usage \
  ... \
  terpomo/pmitz-remoteserver:0.10.0
```

The directory must be writable by the `pmitz` user of the container.

**Link to a sandbox, a workspace or an account.** Set `PMITZ_USAGE_SHARING_LINK` to the ID of a sandbox you used (the
12-character part of its REST address `https://pmitz-mcp.web.app/sandbox/<id>`), `PMITZ_USAGE_SHARING_WORKSPACE` to a
label of your choice, or `PMITZ_USAGE_SHARING_ACCOUNT` to an account name such as your GitHub login. All three are
optional and sent exactly as you type them.

**Turn it off.** Remove `PMITZ_USAGE_SHARING_ENABLED` or set it to `false`, then restart the container.

The [User Guide](USERGUIDE.md#usage-sharing) describes every field of the report and the embedded Java setup.

## API Examples

Replace `YOUR_API_KEY` with the configured value or the generated key from the container logs.

### Add Product

```bash
curl -X POST http://localhost:8080/products \
  -H "Content-Type: application/json" \
  -H "X-Api-Key: YOUR_API_KEY" \
  -d '{
    "productId": "Library",
    "features": [{
      "featureId": "Books",
      "limits": [{
        "type": "CountLimit",
        "id": "Max books",
        "count": 5,
        "unit": "books"
      }]
    }]
  }'
```

### Check Usage

```bash
# Users
curl -H "X-Api-Key: YOUR_API_KEY" \
  "http://localhost:8080/users/user1/usage/Library/Books"

# Subscriptions
curl -H "X-Api-Key: YOUR_API_KEY" \
  "http://localhost:8080/subscriptions/sub1/usage/Library/Books"

# Directory groups
curl -H "X-Api-Key: YOUR_API_KEY" \
  "http://localhost:8080/directory-groups/group1/usage/Library/Books"
```

### Record Usage

```bash
curl -X POST "http://localhost:8080/users/user1/usage/Library/Books" \
  -H "Content-Type: application/json" \
  -H "X-Api-Key: YOUR_API_KEY" \
  -d '{"units": {"Max books": 2}, "reduceUnits": false}'
```

## Database Access

```bash
# Connect to PostgreSQL started by docker compose
docker compose exec postgres psql -U "${POSTGRES_USER:-pmitz}" -d "${POSTGRES_DB:-pmitz}"

# View tables
\dt dbo.*

# View usage data
SELECT * FROM dbo.usage;

# View subscription data
SELECT * FROM dbo.subscription;
SELECT * FROM dbo.subscription_plan;
```

## Management

```bash
# View status
docker compose ps

# View logs
docker compose logs pmitz

# Stop
docker compose down

# Stop and remove data
docker compose down -v
```
