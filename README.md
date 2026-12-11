# BlueChat

BlueChat is a chat-first AI agent that integrates with a BlueChat messaging relay and optional
Google Calendar + other tools. Built with Spring Boot + OpenAPI.

## Features
- BlueChat webhook ingestion + reply tools
- Optional Google Calendar integration (OAuth)
- Optional GIF replies via Giphy
- OpenAI Responses API support (including image generation, web search)
- OpenAPI spec and generated TypeScript client
- Optional self-hosted Hindsight memory for canonical users and shared group audiences
- Website account dashboard, support contact form, terms/privacy pages, and admin abuse controls
- Subscription billing through Stripe and BTCPay
- Rich texting support (thread replies, reactions, message effects)
- Group management (set group title, set group photo from prompt, retrieve current group photo)
- Understands and responds to images sent in texts
- Dining room wallart MCP tools for current-art photos, uploaded-image display, and image composition
- "Responsiveness" tool - in which you can change the system prompt to drive how the model reacts / interacts (eg "Chat go in to silent mode")
- Global "contact book"

![screenshot1](./images/screen1.png)
![screenshot2](./images/screen2.png)
![screenshot3](./images/screen3.jpg)

## Images in chat

In a BlueBubbles chat with the ChatGPT model selected, ask BlueChat to draw or edit an image and it sends the generated
photo directly to the conversation. Attached photos can serve as editing references. Ordinary
image requests use the built-in image-generation tool; wall-art tools are used when you explicitly
ask to display artwork on the wall. ChatGPT uses GPT-5.6 Terra by default, with the existing GPT Image
1.5 generator. Images produced alongside other tool calls are retained for delivery, including
multiple completed images from the same turn.
LXMF remains text-only and does not enable image generation.

## Current group photo

Ask “Show me this group’s current photo” to use `get_group_icon`. It fetches the current
BlueChat group’s icon from BlueBubbles and sends a copy as an image in the same chat, without
changing the icon. The tool takes no chat identifier and is unavailable in direct or LXMF chats.
If the photo is not stored on the BlueBubbles server Mac, it reports that the photo is unavailable.
Downloads are limited to 10 MiB and 20 million pixels; supported macOS formats such as TIFF are
converted to PNG. Photo delivery uses the existing response quota and workflow checks.

## Wallart from iMessage

In conversations allowed by `WALLART_MCP_ALLOWED_PARTICIPANT`, you can ask:

- “Show me the current wall art” to receive the stored display image as an iMessage photo.
- Send a photo with “Put this on the wall” to display it without AI generation.
- Send photos with “Combine these into a watercolor scene for the wall” to compose and display art.
- “Add this person to the current wall art” with an attached photo to use the current artwork as the base.
- “Use everyone’s contact photos from this chat to make a group portrait for the wall.”
- “Use this group’s photo as the base scene, and add these attached people to the wall art.”
- “Show some new random art” to run the server's prompt tournament.

Contact-photo compositions use the BlueBubbles server’s saved contacts, then shared iMessage profile
photos when the Private API and profile sharing are available. The bridge verifies current chat
participants, combines phone/email aliases for one contact, and reports missing or unsupported photos
so the assistant can request attachments. It never silently leaves someone out of an “everyone”
request. Photos can be avatars or Memoji; they are not guaranteed to be real faces. Supported native
contact image formats such as TIFF are converted to PNG. Contact photos can be mixed with attached
photos and current art, within the server’s 16-image limit.

Use `source=group_icon` in `showImage` or `composeArt` to transfer the current group photo directly;
calling `get_group_icon` first is unnecessary. It can be combined with attachments, current art, or
participant photos in a composition.

Photos can accompany the prompt, be selected by replying to their message, or be selected from
message history in the same conversation. The model selects references and their order; the bridge
fetches and transfers image bytes directly. Arbitrary attachment URLs and photos from other chats
are not accepted. BlueBubbles' converted attachment download supports iPhone photos when it returns
PNG/JPEG; the bridge detects the actual format instead of relying on the original HEIC MIME label.
For wall art, BlueChat scales photo attachments over 20 million pixels proportionally to a longest
edge of 1536 pixels before submission.

The server must advertise `showNewArt`, `getCurrentArt`, `showImage`, `composeArt`, and `getArtStatus`
at the configured `WALLART_MCP_BASE_URL` / `WALLART_MCP_ENDPOINT`. Composition accepts 1–16 PNG/JPEG
references with descriptions: at most 10 MiB and 20 million pixels each, 20 MiB total (also subject
to the server's PNG conversion limit). Direct display uses one image; the server converts it to
JPEG without resizing, with black behind transparency.

Submissions return a workflow ID. `getArtStatus` distinguishes pending work from completed server
deployment or failure; neither it nor the stored image confirms the physical screen's state.

## Requirements
- Java 25 (project uses Gradle toolchains; use `nix develop` for the pinned toolchain)
- Node 24.11+ (for the Babel 8 frontend toolchain)
- Postgres (for app data + Google OAuth tokens)
- BlueChat/BlueBubbles relay server reachable by the agent
- OpenAI API key

## Local development

Backend (Postgres + Spring Boot):

```bash
nix develop
bbagent-postgres-start
./gradlew bootRun
```

The dev shell includes a local Postgres server and the Stripe CLI. `bbagent-postgres-start`
initializes `.dev/postgres` on first run and starts Postgres on `localhost:5432` with the
default app credentials (`postgres` / `postgres`). Stop it with:

```bash
bbagent-postgres-stop
```

For Stripe webhooks during local development, sign in to Stripe CLI and forward events to the
subscription provider webhook:

```bash
stripe login
export STRIPE_WEBHOOK_SECRET="$(stripe listen --print-secret)"
./gradlew bootRun
```

Then, in a second dev shell:

```bash
bbagent-stripe-listen
```

Frontend:

```bash
nix develop --command npm --prefix frontend install
nix develop --command npm --prefix frontend run dev
```

The Vite dev server runs on `http://localhost:5174` and proxies `/api` to the Spring Boot app on
`localhost:8080`.

## Nix builds

The production build is Nix-first. The app JAR, frontend Node modules, generated-client Node
modules, and container image tarballs are all flake outputs.

```bash
nix build .#app
```

Linux image outputs are built by CI on Ubuntu:

```bash
nix build .#app-image -o result-app-image
nix build .#lxmf-bridge-image -o result-lxmf-bridge-image
docker load --input result-app-image
docker load --input result-lxmf-bridge-image
```

From macOS, use the explicit Linux package paths with a configured Linux builder:

```bash
nix build .#packages.x86_64-linux.app-image
nix build .#packages.x86_64-linux.lxmf-bridge-image
```

Gradle dependencies are recorded in `nix/gradle-deps.json` through nixpkgs' Gradle MITM cache.
Regenerate that cache after Gradle dependency changes:

```bash
script="$(nix build .#app.mitmCache.updateScript --print-out-paths --no-link)"
"$script"
```

Frontend dependencies remain locked by `frontend/package-lock.json`. The generated OpenAPI
TypeScript client uses `nix/typescript-client/package-lock.json`, mirroring the package manifest
emitted by OpenAPI Generator so Nix can prebuild its `node_modules`.

## Configuration

BlueChat currently uses a BlueBubbles relay for messaging. Add a webhook pointing to this server.
The path is `http://$bb_agent_host:$bb_agent_port//api/v1/bluebubbles/messageReceived.message`.

All configuration is via environment variables (with defaults in
`src/main/resources/application.properties`).

Required:
- `OPENAI_API_KEY`
- `BLUEBUBBLES_PASSWORD`
- `BLUEBUBBLES_BASE_PATH` (or `bluebubbles.basePath` in properties)
- `POSTGRES_JDBC_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`
- `MEM0_API_KEY` (TODO: Make optional)

### Image blob storage

The production Deployment mounts `BucketInfo` from the BlueChat COSI
`BucketAccess` Secret. Spring uses RustFS when the `prod` profile is active and
`BBAGENT_BLOB_STORE_BUCKET_INFO_PATH` points to that file. Other runs use the
in-memory cache. The Kubernetes Deployment waits for the Secret to be provisioned.

RustFS keeps image blobs readable for one hour across worker restarts. Its bucket
lifecycle rule expires those objects after one day on the server's lifecycle schedule.

### Shared agent workers

Both inbound transports commit verified messages to a Postgres inbox before
acknowledging them. Workers process the head of each conversation, persist the
prepared Cadence start, and retry that same workflow ID after an interruption.
Pending turns and response versions live in Postgres. Outbound attempts reserve a
stable delivery ID before calling a transport. A receipt can confirm an ambiguous
attempt on a different worker. An unresolved attempt stays uncertain so a retry
cannot send it again. The LXMF bridge keeps its receipts on its existing volume.

Cadence measures the complete serialized payload. Above 128 KiB it stores the
bytes in RustFS and passes a versioned, content-addressed OpenAPI reference.
Ordinary workflow payloads expire after seven days, which covers the production
domain's three-day history retention. Scheduled workflow inputs and metadata can
outlive that window and use a retained prefix. Inline payloads already in history
remain readable.

New inbox and scheduled workflows use the versioned shared task list. Workers
also poll the old task list using its inline format, so an older worker can
finish an existing execution during rollout. Validate duplicate ingress,
workflow handoff, and ambiguous delivery on two workers before raising the
production replica count.

### Messaging Terms agreement

`BBAGENT_TERMS_REQUIRED` defaults to `true`. Set it to `false` to let otherwise
eligible inbound messages continue without the app's Terms prompt, including its
18+ attestation, or agreement classification. This does not record acceptance: existing `terms_accepted_at`
values remain unchanged, and accounts without acceptance will be prompted again
when the flag is re-enabled. Authentication, sender/account identity, blocks,
integration permissions, rate/spend limits, and model selection are unchanged.
The current production manifest explicitly sets this flag to `false`.

Keep the scheduled LXMF canary's `CANARY_TERMS_REQUIRED` setting aligned with
the app flag; it defaults to `true` and fails if the observed mode differs.
Its dedicated `lxmf-free-tier-canary` Kustomize image alias allows updating the
canary artifact independently of the running bridge Deployment image.

### Decisions API

BlueChat uses OpenAI's `/v1/decisions` through the existing LiteLLM `OPENAI_BASE_URL`
and `OPENAI_API_KEY`. The key must have access to `openai/gpt-6-luna`, and the proxy must
support the OpenAI Decisions request format. Normal chat and memory extraction still use
their existing Responses models. The small Decisions HTTP client is isolated from the
Responses SDK so this beta endpoint does not require changing the chat SDK or public APIs.

An incoming-message check batches response mode, likely tools, and substantive feedback.
It chooses `NO_RESPONSE`, an emoji reaction, or the normal full response flow. Native reactions
use the existing `send_reaction` tool (thumbs up, heart, laugh, emphasis, thumbs down, or question).
Personal good news and lightweight acknowledgements can receive a reaction; bare thanks after
a completed answer and unrelated chatter can remain silent. A successful reaction ends with
`NO_RESPONSE` internally, without an additional text reply or a Responses model call. Failed or
unsupported reactions return to the normal response flow. Reactions use the existing quota and
workflow-validity checks and a separate reaction workflow, preserving an active substantive task.

Only confidently unnecessary messages are suppressed; explicit `Chat` invocations, short
task-control replies, attachments, and poll events continue to the agent. Suppressed turns
remain in history and do not supersede an active workflow. Suggested tools are rechecked
against current account and transport permissions, and tool search remains available.
Feedback classification supplies a recording hint to the agent; it does not independently
create an issue or duplicate the existing feedback tool.

Background checks reject confidently unsuitable memory candidates and unhelpful catchups.
Existing memory evidence validation, membership checks, opt-in, quiet hours, deduplication,
and quotas remain authoritative. Terms acceptance keeps its deterministic affirmative fast
path; other messages require a Decisions probability of at least 0.98. Unavailable or refused
terms decisions are rejected, while other unavailable decisions preserve the existing flow.

Configuration (mirrored in test properties, with Decisions disabled by default in tests):

- `BBAGENT_DECISIONS_ENABLED` defaults to `true`; set `false` to restore the previous behavior.
- `BBAGENT_DECISIONS_MODEL` defaults to `openai/gpt-6-luna` (the LiteLLM alias).
- `BBAGENT_DECISIONS_TIMEOUT` defaults to `PT3S`; there are no immediate retries.
- `BBAGENT_DECISIONS_FAILURE_BACKOFF` defaults to `PT30S` after provider or protocol failures.
- `BBAGENT_DECISIONS_MAX_INPUT_CHARACTERS` defaults to `64000`; oversized evidence falls back
  instead of being truncated into a potentially misleading classification.
- Individual switches default to `true`: `BBAGENT_DECISIONS_PARTICIPATION_ENABLED`,
  `BBAGENT_DECISIONS_REACTIONS_ENABLED`, `BBAGENT_DECISIONS_TOOL_PRELOADING_ENABLED`, `BBAGENT_DECISIONS_FEEDBACK_ENABLED`,
  `BBAGENT_DECISIONS_MEMORY_REVIEW_ENABLED`, `BBAGENT_DECISIONS_CATCHUP_ENABLED`, and
  `BBAGENT_DECISIONS_TERMS_ENABLED`.

Requests are limited to four concurrent calls per process. Missing or refused answers are
unknown, never implicitly false. Decision hints travel in the Cadence workflow payload, so
tool-loop iterations do not repeat classification. Scheduled workflows bypass the incoming
participation gate and retain the existing execution path.

Run offline tests with `nix develop --command ./gradlew test --tests '*decisions.*'`.
The opt-in live suite uses synthetic evidence and the actual tool catalog without sending
messages, executing tools, creating issues, or writing memories:

```bash
BBAGENT_DECISIONS_LIVE_TEST=true nix develop --command ./gradlew test --tests '*DecisionsLiveIntegTest'
```

It uses the existing credential injection in `build.gradle`. The BlueBubbles Grafana dashboard
includes request count, mean latency, and applied-outcome panels for the low-cardinality
`bbagent.decisions.*` metrics, including `operation=response_mode` with `reaction`, `no_response`,
and `full_response` outcomes. Synthetic tests help catch routing regressions but do not establish
accuracy across all real conversations; review suppression and fallback rates after deployment.

Optional (Google Calendar):
- `GCAL_OAUTH_CLIENT_SECRET_PATH` (Google OAuth client JSON)
- `GCAL_OAUTH_REDIRECT_URI` (e.g. `http://localhost:8080/api/v1/gcal/completeOauth.gcal`)
- `GCAL_OAUTH_STATE_SECRET` (HMAC secret for OAuth state JWT)

Optional (Giphy):
- `GIPHY_API_KEY`

Optional (help/contact form):
- `CAP_BASE_URL` (defaults to `https://cap.bre.land`)
- `CAP_CONTACT_SITE_KEY`
- `CAP_CONTACT_SECRET_KEY`
- `CAP_CONTACT_REQUIRED` (defaults to `true`)
- `LINEAR_API_KEY`
- `LINEAR_TEAM_ID` (optional explicit team id; otherwise matches `LINEAR_TEAM_KEY` or
  `LINEAR_TEAM_NAME`, default `bluechat`, then falls back to the only available team)
- `LINEAR_CONTACT_LABEL` (defaults to `Contact/Help`; must exist unless
  `LINEAR_CREATE_MISSING_LABELS=true`)

The contact form is served at `/help` and `/contact`. It loads public CAPTCHA config from
`/api/v1/contact/get.contactConfig`, verifies Cap tokens server-side, and creates Linear help/contact
issues for admin review. The response's `message_id` is the Linear issue identifier or ID. The
production Cap 1Password item is `cap-bbagent-contact` with `site-key` and `secret-key` fields;
`build.gradle` pulls these into `bootRun` and test JVMs when available.

Optional (subscription billing):
- `SUBSCRIPTIONS_ENABLED`
- `SUBSCRIPTIONS_DEFAULT_PROVIDER` (`stripe` by default)
- `SUBSCRIPTION_PREMIUM_PRICE_AMOUNT` (fallback display amount, defaults to `5.00`)
- `SUBSCRIPTION_PREMIUM_TRIAL_DURATION_DAYS` (defaults to `30`)
- `STRIPE_API_KEY`, `STRIPE_WEBHOOK_SECRET`, `STRIPE_PRODUCT_ID`, `STRIPE_PRICE_ID`
- `STRIPE_SUBSCRIPTION_PREMIUM_PRICE_AMOUNT` (card display amount, defaults to `5.00`)
- `STRIPE_TEST_MODE_ONLY` (defaults to `true`)
- `BTCPAY_BASE_URL`, `BTCPAY_API_KEY`, `BTCPAY_STORE_ID`, `BTCPAY_WEBHOOK_SECRET`,
  `BTCPAY_SUBSCRIPTION_OFFERING_ID`, `BTCPAY_SUBSCRIPTION_PLAN_ID`
- `BTCPAY_SUBSCRIPTION_PREMIUM_PRICE_AMOUNT` (Bitcoin display amount, defaults to `4.00`)

The account page shows available providers when the user is not already subscribed and links to the
provider portal for manage/cancel when a subscription exists. Bitcoin checkout is displayed as
`4.00` USD monthly by default, while Stripe/card checkout is displayed as `5.00` USD monthly by
default. Provider checkout charges still come from the configured BTCPay plan and Stripe Price IDs.
New checkout sessions include a 30-day Premium trial by default; Stripe receives that duration from
the app checkout request, while BTCPay receives a trial checkout flag for the configured plan.
Stripe local development can use `bbagent-stripe-listen` from the Nix shell to forward subscription
webhook events.

## Google Calendar OAuth

The OAuth callback is handled by:
```
/api/v1/gcal/completeOauth.gcal
```

OAuth tokens are stored in Postgres. If you change OAuth client settings, update the redirect URI
to match your deployment.

## OpenAPI / generated clients

When adding or modifying REST APIs to regen the server stubs:

```bash
nix develop --command ./gradlew openApiGenerate copyClientToFrontend --rerun-tasks
```

The frontend should use the generated TypeScript client in `frontend/src/client`.

## BlueChat Messaging Relay

You almost certainly will want a dedicated machine running the BlueBubbles relay with its own
messaging account. It can be just an email-only account. BlueBubbles can be a pain to set up and may
require weakening security settings on that machine. It is best if this is a spare, isolated host
that remains generally unused. I spent a lot of time building the OpenAPI spec for BlueBubbles - I
hope it's useful.

> ⚠️⚠️⚠️⚠️⚠️⚠️ **Important - do not use your own personal messaging account for running this service.
> Dedicated relay accounts are easier to isolate, rotate, and suspend if abuse or provider-side
> filtering occurs.**

## Testing

Tests run with an in-memory H2 database by default, and Flyway migrations enabled.

```bash
nix develop --command ./gradlew test
```

The full suite includes live-network integration coverage. If
`NominatimReverseLookupIntegTest.testReverseLookup()` fails because Nominatim times out or returns
changed external address data, rerun focused tests for the feature under review and treat that as an
ambient live-service failure.

To run the local suite without live service calls or 1Password prompts, use

```bash
CI=true nix develop --command ./gradlew test -PskipLiveTests=true
```

Tag tests that call external services with `@Tag("live")`. Tests against local HTTP fixtures and H2
stay in the local suite.

On macOS, the two BlueBubbles tests that modify a live conversation require a disposable group.
Setting `BBAGENT_MUTABLE_TEST_GROUP_GUID` enables the test that replaces its name with a random UUID.
Also setting `BBAGENT_TEST_GROUP_ICON` to a local image path enables the test that replaces its icon.
Both changes persist. Leave these variables unset for normal development.

Useful focused checks for recent billing/contact/admin work:

```bash
nix develop --command ./gradlew test \
  --tests 'io.breland.bbagent.server.contact.*' \
  --tests 'io.breland.bbagent.server.controllers.AdminControllerTest' \
  --tests 'io.breland.bbagent.server.agent.BBMessageAgentTest' \
  --tests 'io.breland.bbagent.server.subscriptions.*'
```

## Admin abuse controls

Admins can block or unblock processing from `/admin`. Blocks are stored on the canonical
`agent_accounts` row and can be applied by account id, website subject/email, BlueChat email/phone,
or LXMF address. Blocked accounts are dropped before terms gating, model calls, or workflow launch.

## Deploying

An example kubernetes deployment spec with all the resources is provided in `manifests/bluebubbls-chatgpt-agent`. You'll need to adjust the secrets and URLs accordingly.

## Optional long-term memory

[Hindsight memory](docs/hindsight-memory.md) is disabled by default. Enable it with
`HINDSIGHT_ENABLED=true` and `HINDSIGHT_BASE_URL`; set `HINDSIGHT_API_KEY` if your server requires
bearer authentication. Personal memories follow canonical accounts; group memories use separate
audience banks and group opt-in. Retrieval is encouraged for substantive requests, while retention
remains selective. The integration starts empty and imports no existing provider memories.

See the [configuration, authorization, and operations guide](docs/hindsight-memory.md) for limits,
queued writes, deletion, and deployment details.
