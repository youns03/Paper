# Paper Document API (initial milestone)

This service is an independent first backend milestone. It performs real digital-text extraction from PDFs with PyMuPDF and real OCR on scanned pages/images with Tesseract. It does not yet provide layout/table reconstruction or Android integration.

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

- `GET /health`
- `POST /documents` — multipart file upload; validates file signature and content, size limit defaults to 50 MiB.
- `POST /documents/{id}/analyze?languages=ara,fra,eng` — starts page-by-page analysis and returns a job.
- `GET /jobs/{id}` — polls status/progress.
- `POST /jobs/{id}/retry` — reruns a failed job.
- `GET /documents/{id}/structure` — gets the versioned JSON structure when available.

Interactive API docs are available at `/docs` while the service is running.

## Tests

```bash
pytest -q
```

The tests cover digital PDF text extraction, real-content validation, the structure readiness contract, and an English image OCR smoke test (skipped when the Tesseract executable is unavailable). Representative Arabic/French OCR accuracy fixtures and Android-to-API tests are still pending.

## Operational limits

This milestone stores files in a local directory and job/document metadata in SQLite. FastAPI background tasks are process-local; they are not a durable distributed queue. Do not expose it to the public internet as-is. Authentication, TLS termination, retention/deletion policy, rate limiting, durable job recovery, and deployment monitoring are required before production use.
