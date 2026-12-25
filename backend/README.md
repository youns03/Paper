# Paper Document API

FastAPI service behind the Waraq Studio Android app. It extracts digital PDF text and performs OCR on scanned pages/images with Tesseract (Arabic by default; optional French and English). Results use a versioned JSON structure with normalized bounding boxes, confidence, reading order, language/direction, source provenance, and optional editable table data.

## Run locally

Install Tesseract with Arabic, French, and English trained data, then:

```bash
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
export PAPER_API_TOKEN="$(python -c 'import secrets; print(secrets.token_urlsafe(48))')"
export PAPER_REQUIRE_AUTH=1  # also the secure default; set 0 only for isolated local development
export PAPER_DATA_DIR=./data
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Do not commit a real API token. In production, inject it from a secret manager, terminate TLS at a reverse proxy, and persist PAPER_DATA_DIR on a durable volume.

## Docker

Recommended single-instance deployment (binds to localhost by default, requires a token, persists data, runs as non-root):

```bash
cp .env.example .env
# Replace PAPER_API_TOKEN with: python -c 'import secrets; print(secrets.token_urlsafe(48))'
docker compose up -d --build
docker compose logs -f
```

For an Android phone running a Debug build on the same trusted private LAN, set PAPER_BIND_HOST=0.0.0.0 in .env and allow the port only on that LAN. Use the host's private IP in Android Settings. Release builds reject HTTP and require HTTPS. Keep the shared Bearer token configured. Do not expose this port directly to the public internet. The Compose profile is not a substitute for a public HTTPS reverse proxy, external rate limiting, backup policy, monitoring, and a multi-user identity layer.

Manual Docker run (from this directory):

```bash
docker build -t paper-document-api .
docker run --rm -p 8000:8000 \
  -e PAPER_API_TOKEN="$PAPER_API_TOKEN" \
  -e PAPER_REQUIRE_AUTH=1 \
  -v "$PWD/data:/var/lib/paper" paper-document-api
```

### Optional PaddleOCR / PP-StructureV3 profile (self-hosted layout + tables + Arabic OCR)

For production Arabic layout and table extraction, deploy the optional `paddle` profile on a Linux server (CPU works for light testing, GPU strongly recommended for 100–200 page PDFs):

```bash
# CPU profile:
docker compose --profile paddle up -d --build paper-api-paddle
```

Models are stored on the persistent `paper_models` volume (`PAPER_MODEL_DIR=/var/lib/paper/models`). Hardware sizing depends on chosen PP-StructureV3 sub-models, page DPI, and batch size; do not assume 8 GB VRAM is sufficient for concurrent large-document jobs without profiling on your target host.

The host must provide the token securely. The image does not contain a production secret.

## API outline

- GET /health — public liveness probe.
- GET /ready — public database + active OCR engine readiness probe.
- GET /v1/engines — protected status report of installed OCR engines, hardware mode (CPU/GPU), and fallback configuration.
- GET /v1/session — protected probe; returns authenticated=true only when the Bearer token is valid.
- POST /v1/documents — upload PDF/PNG/JPEG/TIFF, with optional repeated `enhanced_pages` image parts named `page_<index>.png` or `.jpg` from Android preprocessing. Validates magic bytes and file contents; default source-file size limit 250 MiB (PAPER_MAX_UPLOAD_BYTES), enhanced-page-image total limit 250 MiB (PAPER_MAX_ENHANCED_UPLOAD_BYTES), and page limit 500 (PAPER_MAX_PAGES).
- POST /v1/documents/{id}/analysis-jobs?languages=ara (or ara,fra,eng for mixed-language pages) — stores a queued job in SQLite and returns 202.
- GET /v1/jobs/{id} — returns status, progress, stage, error, timestamps, and final structure when available.
- POST /v1/jobs/{id}/pause — cooperatively pauses an active job without discarding completed page checkpoints.
- POST /v1/jobs/{id}/resume — resumes a paused or cancelled job from its persisted page checkpoints.
- POST /v1/jobs/{id}/cancel — cooperative cancellation checked between pages.
- POST /v1/jobs/{id}/retry — queues a failed/partially failed job again. Completed page checkpoints are reused.
- GET /v1/documents/{id}/structure?schema=1|2 — retrieves the versioned structure (`1` default for compatibility; `2` returns `elements[]`, `table_v2.cells[]` with spans, `direction`, `rotation`, `engine_version`, `preprocessing_profile`).
- GET /v1/documents/{id}/structure/manifest?schema=1|2 — returns document metadata without page payloads.
- GET /v1/documents/{id}/pages/{page_index}?schema=1|2 — returns one persisted page; use this for long PDFs.
- GET /v1/documents/{id}/export?format=html|md|json — server-side Document Reconstruction Engine export (XSS-escaped printable RTL HTML with `rowspan`/`colspan` tables, Markdown, or Schema v2 JSON).
- DELETE /v1/documents/{id} — deletes the document record, jobs, page checkpoints, and stored file.

Legacy non-versioned routes remain for compatibility. Interactive API docs are available at /docs; keep these docs private in production if endpoint discovery is not intended.

All document/job endpoints (including versioned and legacy aliases) are protected when PAPER_API_TOKEN is set or PAPER_REQUIRE_AUTH=1. The comparison uses constant-time hmac.compare_digest. Health/readiness/docs routes are intentionally public.

## Processing and persistence

Job metadata, selected languages, and per-page results are stored in SQLite. PDF analysis renders and processes one page at a time, persists each page checkpoint, and loads only that page's checkpoint when resuming. For documents above 20 pages, the job result stores a small manifest rather than an in-memory array of every page; the Android client fetches pages one at a time and converts each immediately. This avoids a second full wire-format copy of a 100–200 page document. The legacy full-structure endpoint remains available but intentionally materializes all pages in its response. A single in-process worker polls and atomically claims queued jobs. At startup, jobs left in running are returned to queued; completed page checkpoints are skipped, and only unfinished/failed pages are retried.

This is durable across a process restart when the SQLite database and uploaded files are on persistent storage. It is not a distributed queue and is not safe for horizontal scaling as a multi-instance service: each process currently runs its own recovery/worker lifecycle and there is no lease heartbeat or shared distributed scheduler. Run one backend instance until this architecture is upgraded.

Cancellation is cooperative. If a Tesseract call is already in progress, that call can finish before the worker notices cancellation.

## Extraction capabilities and limits

### Digital PDFs

- pdfplumber extracts text lines and normalized bounding boxes; pypdfium2 renders pages that need OCR.
- pdfplumber's `Page.find_tables()` extracts tables whose grid/borders are detectable in a digital PDF. The API returns type=table and table_data.rows, has_header_row, and is_rtl.
- Text lines overlapping a detected table are excluded from the regular paragraph list to avoid duplicating table contents.

This is a baseline for native/digital PDF tables. It does not infer merged-cell semantics, complex spanning headers, borderless tables, or reliable multi-column reading order.

### Scanned PDFs and images

- Tesseract OCR returns line text, confidence, bounding boxes, and a basic RTL flag when Arabic characters are present.
- Scanned-page table structure is not detected by the current OCR path. OCR text does not automatically become editable table rows/cells.
- The current Arabic OCR benchmark uses eight generated images, not an independent real-document corpus. The recorded Tesseract Arabic results are CER 18.30%, WER 31.57%, and exact-normalized match in 37.5% of cases. Mixed-language samples are particularly error-prone. The OCR input now receives grayscale/autocontrast normalization before Tesseract, but this is a preprocessing improvement, not proof of high accuracy. Do not present this as production accuracy. A synthetic Arabic OCR smoke test checks that Arabic script is returned with RTL metadata; it does not replace a real-world ground-truth benchmark.

## Authentication model

The current mechanism is a shared service Bearer token:

- Set PAPER_API_TOKEN to the same secret held by the app operator.
- Set PAPER_REQUIRE_AUTH=1 in deployment so a missing token fails closed.
- Android stores the configured token encrypted with a non-exportable Android Keystore key and sends it as Authorization: Bearer.
- /v1/session verifies the configured token from Android Settings.

This does not provide separate users, tenant isolation, per-document ownership, token issuance/revocation, or quotas. Anyone who has the shared token can access every document in this backend. Do not use it as a public multi-user service without adding an identity and authorization layer.

## Deployment controls still required

Before exposing the service publicly, add/configure:
- HTTPS/TLS termination and secure proxy headers.
- Rate limiting and request concurrency limits.
- Per-page timeouts and stronger PDF parser sandboxing.
- Disk usage monitoring, retention/deletion policies, and encrypted backups.
- Operational logs, metrics, alerts, and tested restore procedures.
- A multi-instance-safe queue/lease model if horizontal scaling is needed.

## Tests

```bash
pip install -r requirements-dev.txt
pytest -q
```

Tests cover real digital PDF extraction, file validation, API versioning, token checks, queue processing, checkpoint persistence, cancellation, deletion, bordered digital-PDF table extraction, an Arabic-script OCR smoke test, and a generated 200-page PDF processed through page checkpoints and paged retrieval. The Tesseract smoke test depends on the system executable and is skipped when it is unavailable. Android unit tests cover DTO mapping and URL validation; full on-device end-to-end testing remains separate.

## Licenses

- FastAPI, Starlette, Uvicorn, python-multipart, httpx, pytest — MIT/BSD (see package notices).
- pdfplumber — MIT; pdfminer.six — MIT; pypdfium2 — Apache-2.0 / BSD-3-Clause. Include the license notices shipped with the selected PDFium wheel and its bundled dependencies.
- Pillow — HPND / Pillow License.
- pytesseract — BSD-3-Clause.
- Tesseract and ara/fra/eng trained data — Apache-2.0.
