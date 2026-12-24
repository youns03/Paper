# Paper Document API

This service is the document-processing backend for the Waraq Studio Android app. It performs real digital-text extraction from PDFs with PyMuPDF and real OCR on scanned pages/images with Tesseract (`ara`, `fra`, `eng`). Results are returned as a versioned JSON structure with normalized bounding boxes, confidence, reading order, detected language/direction, and per-block provenance (`source`).

The Android app (`app/`) talks to this API through Retrofit/OkHttp/Moshi: it uploads the local file once, starts an analysis job, polls job progress, then fetches the structure and converts it into editable `DocumentPage`/`DocumentBlock` models. See "Android integration" below.

## Run locally

Install Tesseract and its Arabic, French, and English trained data on the host, then:

```bash
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
PAPER_DATA_DIR=./data uvicorn app.main:app --host 127.0.0.1 --port 8000
```

OCR language codes accepted by Tesseract include `ara`, `fra`, and `eng`; the default is all three. Python packages alone do not install the Tesseract system executable or its trained language data.

## Docker

From this directory:

```bash
docker build -t paper-document-api .
docker run --rm -p 8000:8000 -v "$PWD/data:/var/lib/paper" paper-document-api
```

## API outline

- `GET /health` — liveness probe; returns `{"status": "ok", "service": "paper-document-api"}`.
- `POST /documents` — multipart file upload (`file` field); validates the real file signature/content (PDF/PNG/JPEG/TIFF), size limit defaults to 50 MiB (`PAPER_MAX_UPLOAD_BYTES`), page limit defaults to 500 (`PAPER_MAX_PAGES`). Returns `201` with the public document record.
- `GET /ready` — checks the local persistence dependency.
- `POST /v1/documents` — versioned form of upload; legacy routes remain available during migration.
- `POST /v1/documents/{id}/analysis-jobs?languages=ara,fra,eng` — starts page-by-page analysis (`202`) and returns a job. Re-calling while a job is queued/running/completed returns the existing job instead of duplicating work.
- `GET /v1/jobs/{id}` — polls status (`queued|running|completed|completed_with_errors|failed|cancelled`), progress `0..1`, current stage, error, and the final structure result when finished.
- `POST /v1/jobs/{id}/cancel` — marks a queued/running job cancelled; the current process checks this flag between pages.
- `POST /jobs/{id}/retry` — reruns a failed job (`202`); returns `409` for jobs that are not failed.
- `GET /documents/{id}/structure` — gets the versioned JSON structure (`schema_version: "1.0"`); returns `409` until analysis has produced a structure.
- `DELETE /documents/{id}` — deletes the document record, its jobs, and the stored file (`204`).

Interactive API docs are available at `/docs` while the service is running. New Android clients use `/v1`; unversioned routes are compatibility aliases.

### Structure contract (v1.0)

```json
{
  "schema_version": "1.0",
  "document_id": "...",
  "source_filename": "sample.pdf",
  "page_count": 1,
  "pages": [
    {
      "id": "...",
      "page_index": 0,
      "width": 595,
      "height": 842,
      "source": "digital_pdf_text | tesseract_ocr | unprocessed",
      "blocks": [
        {
          "id": "...",
          "page_index": 0,
          "type": "heading | paragraph",
          "text": "...",
          "original_text": "...",
          "language": "ar | fr | en | und",
          "direction": "rtl | ltr",
          "confidence": 1.0,
          "reading_order": 0,
          "bbox": [0.0, 0.0, 1.0, 1.0],
          "source": "digital_pdf_text | tesseract_ocr"
        }
      ],
      "error": null
    }
  ]
}
```

`bbox` values are normalized to the page (`0..1`). Digital PDF text uses confidence `1.0` with source `digital_pdf_text`; scanned content uses Tesseract word confidences averaged per line with source `tesseract_ocr`. Per-page failures are reported in `page.error` and the job ends as `completed_with_errors` unless every page failed.

## Android integration

- The app stores a validated `backendBaseUrl` in DataStore (Settings screen). HTTPS is required for public hosts; plain HTTP is accepted only for local development hosts (emulator `10.0.2.2`, `127.0.0.1`, `localhost`, private LAN addresses). Default: `http://10.0.2.2:8000/` (emulator alias for the host running this service).
- `BackendDocumentAiRepository` uploads the file once (`POST /documents`), starts analysis, polls `GET /jobs/{id}` with progress callbacks into the pipeline UI, then fetches `GET /documents/{id}/structure` and maps blocks to `DocumentBlock` (preserving text, original text, language, direction, confidence, reading order, bbox, and source).
- If the server is unreachable or returns an error, the OCR pipeline stage fails explicitly with an Arabic, user-readable message. No placeholder/fake OCR text is ever produced.
- Rewrite/AI writing is not exposed by this backend yet; the app reports that honestly instead of inventing suggestions.

## Tests

```bash
pytest -q
```

The tests cover digital PDF text extraction, real-content validation, the structure readiness contract, versioned upload, cancellation state, document deletion (record + stored file), and an English image OCR smoke test (skipped when the Tesseract executable is unavailable). Representative Arabic/French OCR accuracy fixtures and Android-to-API integration tests are still pending.

## Licenses

- FastAPI, Starlette, Uvicorn, python-multipart, httpx, pytest — MIT / BSD (see each package).
- PyMuPDF — AGPL-3.0 / commercial dual license. Review before any closed-source redistribution.
- Pillow — HPND (Pillow License, MIT-like).
- pytesseract — BSD-3-Clause. Tesseract OCR engine and `ara`/`fra`/`eng` trained data — Apache-2.0.

## Authentication and recovery

Set `PAPER_API_TOKEN` to require `Authorization: Bearer <token>` on document and job routes. `/health`, `/ready`, and the API documentation remain public for probes. Set `PAPER_REQUIRE_AUTH=1` in production so a missing token is treated as a configuration error rather than silently running without authentication.

Job metadata and page checkpoints are stored in SQLite. When the service starts, jobs left in `running` are moved back to `queued` and resumed in a background recovery task. A completed page is not OCR-processed again during retry or recovery. Cancellation remains cooperative, so an OCR call already running may finish before the worker observes the cancellation flag.

The service still requires TLS termination, a retention policy, rate limiting at the deployment boundary, encrypted backups, monitoring, and a multi-process queue for high availability. SQLite plus the built-in recovery worker is suitable for a single backend instance, not for horizontal scaling. Keep the service private until these deployment controls and the PyMuPDF licensing decision are complete.
