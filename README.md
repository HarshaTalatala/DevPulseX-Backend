# DevPulseX Backend

Spring Boot API for DevPulseX, which tracks how software teams deliver. GitHub reports each push and deployment through a signed webhook, and the API turns them into the four DORA metrics per project. Teams, projects, tasks, issues, GitHub analytics and Trello synchronization sit around that.

- Live: https://devpulse.harshabuilds.tech (use "Try Demo Mode" to look around without an account)
- Frontend: https://github.com/HarshaTalatala/DevPulseX-Frontend

## How it works

```mermaid
flowchart LR
    GH[GitHub repository] -- "push, deployment_status<br/>signed with HMAC-SHA256" --> WH[Webhook endpoint]
    WH -- "verify, drop repeats, store" --> DB[(PostgreSQL)]
    UI[Next.js frontend] -- JWT --> API[REST API]
    API -- "only the caller's teams" --> DB
    DB --> DORA[DORA metrics]
    DORA --> UI
    API -- "timeout, cache, last good result" --> GHAPI[GitHub API]
    API --> TR[Trello API]
```

### Delivery metrics

Connect a project to a repository on the Projects page (or `POST /api/projects/{id}/github-webhook`). The response holds a secret, which is shown once. On GitHub, add a webhook with the payload URL and secret, content type `application/json`, and the events **Pushes** and **Deployment statuses**.

| Metric | Definition here |
| --- | --- |
| Deployment frequency | Successful production deployments per week |
| Lead time | Median time from commit to the first successful deployment that contains it |
| Change failure rate | Failed deployments divided by finished ones |
| Recovery time | Median time from the first failure to the next successful deployment |

Limits worth knowing: an incident caused by a deployment that itself succeeded is not counted as a failure, and only pushes to the default branch are recorded. By default a deployment counts as production if GitHub flags its environment as production or the name starts with "prod"; a different environment name can be set when connecting. Deployments entered by hand count as production.

GitHub can deliver the same event twice or out of order. Each delivery id is stored in the same transaction as its data, and events for one project are processed one at a time, so a repeat changes nothing.

### Design decisions

- **Access follows team membership.** Admins see everything; managers and developers see only projects of their own teams, and list queries filter in SQL.
- **The dashboard query count is constant.** It aggregates with grouped queries. Before, it loaded each project's rows separately:

  | Projects | SQL statements before | after |
  | --- | --- | --- |
  | 1 | 63 | 11 |
  | 10 | 252 | 11 |
  | 50 | 1,092 | 11 |

- **An outage is not reported as zero.** If GitHub fails, the last good result is returned and marked `stale`; without one the API answers 503. A failure is never cached.
- **A matching email does not link accounts.** To link GitHub or Google to a password account, the user has to be signed in to it. Otherwise anyone could register a victim's email first and share the account after the victim's OAuth login.
- **OAuth tokens are encrypted** with AES-GCM before they are stored.

## Stack

- Java 25
- Spring Boot 3.5
- Spring Web MVC and WebFlux
- Spring Data JPA and Hibernate
- Spring Security with JWT authentication
- PostgreSQL in production
- H2 in-memory database for local development by default
- Maven Wrapper
- Springdoc OpenAPI / Swagger UI

## Prerequisites

- JDK 25
- Git
- Optional: PostgreSQL for a persistent local database
- Optional: Docker Desktop for the container workflow

Verify Java:

```powershell
java -version
```

The Maven enforcer requires Java 25.

## Local Development

From the repository root, copy the environment template:

```powershell
Copy-Item .env.example .env
```

Set at least a long local `JWT_SECRET` and `TRELLO_ENC_SECRET` in `.env`. OAuth credentials are required only for the providers you want to use. The default application configuration uses an in-memory H2 database when `SPRING_DATASOURCE_URL` is not set.

Start the API with the Maven Wrapper:

```powershell
.\mvnw.cmd spring-boot:run
```

The API starts on `http://localhost:8080` by default.

To use another port for a local run:

```powershell
$env:SERVER_PORT = "8081"
.\mvnw.cmd spring-boot:run
```

For Bash or macOS/Linux:

```bash
./mvnw spring-boot:run
```

The local H2 database is memory-only and is recreated when the application restarts. Use PostgreSQL when you need data to persist between runs.

## Configuration

Runtime configuration is supplied through environment variables. Do not commit `.env` or real credentials.

| Variable | Local purpose |
| --- | --- |
| `SERVER_PORT` | Local HTTP port. Defaults to `8080`. |
| `SPRING_DATASOURCE_URL` | Optional JDBC URL. If omitted, H2 is used. |
| `DB_USERNAME` / `DB_PASSWORD` | Database credentials. |
| `JWT_SECRET` | Required signing secret for JWTs. Use a long random value. |
| `CORS_ALLOWED_ORIGINS` | Comma-separated frontend origins. |
| `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` | GitHub OAuth credentials. |
| `GITHUB_REDIRECT_URI` | GitHub callback URL, normally `http://localhost:3000/auth/callback`. |
| `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET` | Google OAuth credentials. |
| `GOOGLE_REDIRECT_URI` | Google callback URL, normally `http://localhost:3000/auth/callback`. |
| `TRELLO_KEY` | Trello application key. |
| `TRELLO_SECRET` | Optional Trello application secret. |
| `TRELLO_REDIRECT_URI` | Trello callback URL. |
| `TRELLO_ENC_SECRET` | Required, at least 32 bytes. Encrypts stored GitHub, Google, and Trello tokens. |

Local defaults live in `src/main/resources/application.yml`, which contains no secrets. To override them personally, create a git-ignored `application.properties` next to it. Production overrides are in `src/main/resources/application-prod.properties`.

## API Checks

Health check:

```powershell
Invoke-WebRequest -UseBasicParsing http://localhost:8080/actuator/health
```

Expected response:

```json
{"status":"UP"}
```

When Swagger is enabled, open:

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs`

## API Surface

All application routes are prefixed with `/api`.

| Area | Main routes |
| --- | --- |
| Authentication | `/api/auth/register`, `/api/auth/login`, `/api/auth/github`, `/api/auth/google` |
| Users | `/api/users` |
| Teams | `/api/teams` |
| Projects | `/api/projects`, `/api/projects/{id}/github-webhook` |
| Tasks | `/api/tasks` |
| Issues | `/api/issues` |
| Commits | `/api/commits` |
| Deployments | `/api/deployments` |
| Dashboard analytics | `/api/dashboard/summary`, `/api/dashboard/projects`, `/api/dashboard/users`, `/api/dashboard/delivery-metrics?projectId=&days=30` |
| GitHub webhook | `/api/webhooks/github/{projectId}` (public, authenticated by its signature) |
| GitHub analytics | `/api/github/insights`, `/api/github/repositories` |
| Trello | `/api/trello/boards`, `/api/trello/boards/{boardId}/lists`, `/api/trello/lists/{listId}/cards` |
| Trello sync | `/api/trello/project/{projectId}/sync-tasks` |

All other routes except sign-in and health require a valid JWT. A missing or expired one gets 401, an action the role does not allow gets 403, and a conflict with existing data gets 409.

### Roles

| Role | Can |
| --- | --- |
| `DEVELOPER` | See their teams' projects, move tasks, manage issues, record commits |
| `MANAGER` | Also manage their teams, projects, tasks, deployments and webhooks |
| `ADMIN` | Everything, including deleting and managing users |

New accounts are developers. Make the first admin in the database, then use the Users page for everyone else:

```sql
UPDATE users SET role = 'ADMIN' WHERE email = 'you@example.com';
```

## Tests and Build

Run the test suite:

```powershell
.\mvnw.cmd test
```

Build the deployable JAR:

```powershell
.\mvnw.cmd clean package
```

Build without tests:

```powershell
.\mvnw.cmd clean package -DskipTests
```

The packaged application is written to `target/DevPulseX-Backend-1.0.0-mvp.jar`.

## Docker and Deployment

Build and run the image. It uses the production profile, so pass the production variables:

```bash
docker build -t devpulsex-backend .
docker run --env-file .env -p 8080:8080 devpulsex-backend
```

Render deployment uses the backend `Dockerfile`, `build.sh`, and `start.sh`. Production requires PostgreSQL and the OAuth, JWT, CORS, and Trello variables listed above. See `docs/GO_LIVE_CHECKLIST.md` before releasing.

## Related Documentation

- `docs/GITHUB_ANALYTICS_API.md`
- `docs/POSTMAN.md`
- `docs/TRELLO.md`
- `docs/GO_LIVE_CHECKLIST.md`
