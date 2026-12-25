from __future__ import annotations

import asyncio
import hmac
import json
import os
import re
import shutil
import sqlite3
import uuid
import unicodedata
from contextlib import asynccontextmanager, contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Iterator

import pdfplumber
import pypdfium2 as pdfium
from fastapi import FastAPI, File, HTTPException, Request, Response, UploadFile
from fastapi.responses import JSONResponse, PlainTextResponse
from PIL import Image, ImageFile

from .document_intelligence import (
    SCHEMA_VERSION_V1,
    SCHEMA_VERSION_V2,
    SUPPORTED_OCR_LANGUAGES,
    TableNormalizer,
    build_schema_v2_page,
    contains_arabic,
    detect_direction,
    detect_language,
    strip_page_to_schema_v1,
    table_element_or_unknown,
    upgrade_page_to_schema_v2,
)
from .ocr_engine import OcrDispatcher, PageAnalysis
from .preprocessing import compute_render_scale
from .reconstruction import reconstruct_html, reconstruct_json, reconstruct_markdown

MAX_UPLOAD_BYTES = int(os.getenv("PAPER_MAX_UPLOAD_BYTES", 250 * 1024 * 1024))
MAX_ENHANCED_UPLOAD_BYTES = int(
    os.getenv("PAPER_MAX_ENHANCED_UPLOAD_BYTES", 250 * 1024 * 1024)
)
MAX_PAGES = int(os.getenv("PAPER_MAX_PAGES", "500"))
OCR_LANGUAGES = os.getenv("PAPER_OCR_LANGUAGES", "ara")
TARGET_DPI = int(os.getenv("PAPER_OCR_TARGET_DPI", "250"))
SUPPORTED_IMAGE_SUFFIXES = {".png", ".jpg", ".jpeg", ".tif", ".tiff"}
Image.MAX_IMAGE_PIXELS = 100_000_000
ImageFile.LOAD_TRUNCATED_IMAGES = False

OCR_DISPATCHER = OcrDispatcher()


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat()


class DocumentBusyError(RuntimeError):
    """Raised when a document still has queued or running analysis jobs."""


class Store:
    """Small SQLite persistence layer for document metadata, structures, and job state."""

    def __init__(self, data_dir: Path):
        self.data_dir = data_dir
        self.upload_dir = data_dir / "documents"
        self.upload_dir.mkdir(parents=True, exist_ok=True)
        self.db_path = data_dir / "paper.sqlite3"
        with self.connect() as db:
            db.executescript(
                """
                CREATE TABLE IF NOT EXISTS documents (
                    id TEXT PRIMARY KEY,
                    filename TEXT NOT NULL,
                    media_type TEXT NOT NULL,
                    path TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    page_count INTEGER NOT NULL,
                    created_at TEXT NOT NULL,
                    structure_json TEXT
                );
                CREATE TABLE IF NOT EXISTS jobs (
                    id TEXT PRIMARY KEY,
                    document_id TEXT NOT NULL,
                    languages TEXT NOT NULL DEFAULT 'ara',
                    status TEXT NOT NULL,
                    progress REAL NOT NULL,
                    stage TEXT NOT NULL,
                    error TEXT,
                    result_json TEXT,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    FOREIGN KEY(document_id) REFERENCES documents(id)
                );
                CREATE TABLE IF NOT EXISTS job_pages (
                    job_id TEXT NOT NULL,
                    page_index INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    result_json TEXT,
                    error TEXT,
                    attempt INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY(job_id, page_index),
                    FOREIGN KEY(job_id) REFERENCES jobs(id) ON DELETE CASCADE
                );
                CREATE TABLE IF NOT EXISTS document_page_images (
                    document_id TEXT NOT NULL,
                    page_index INTEGER NOT NULL,
                    path TEXT NOT NULL,
                    media_type TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    created_at TEXT NOT NULL,
                    PRIMARY KEY(document_id, page_index),
                    FOREIGN KEY(document_id) REFERENCES documents(id) ON DELETE CASCADE
                );
                CREATE INDEX IF NOT EXISTS jobs_document_created
                    ON jobs(document_id, created_at DESC);
                CREATE INDEX IF NOT EXISTS job_pages_status
                    ON job_pages(job_id, status);
                """
            )
            columns = {row["name"] for row in db.execute("PRAGMA table_info(jobs)").fetchall()}
            for col_name, col_def in (
                ("languages", "TEXT NOT NULL DEFAULT 'ara'"),
                ("engine", "TEXT"),
                ("model", "TEXT"),
            ):
                if col_name not in columns:
                    db.execute(f"ALTER TABLE jobs ADD COLUMN {col_name} {col_def}")
            page_columns = {row["name"] for row in db.execute("PRAGMA table_info(job_pages)").fetchall()}
            for col_name, col_def in (
                ("engine", "TEXT"),
                ("model", "TEXT"),
                ("preprocessing_profile", "TEXT"),
                ("confidence_avg", "REAL"),
            ):
                if col_name not in page_columns:
                    db.execute(f"ALTER TABLE job_pages ADD COLUMN {col_name} {col_def}")

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        db = sqlite3.connect(self.db_path, timeout=15)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys = ON")
        try:
            yield db
            db.commit()
        except Exception:
            db.rollback()
            raise
        finally:
            db.close()

    def add_document(
        self,
        document: dict[str, Any],
        enhanced_page_images: list[dict[str, Any]] | None = None,
    ) -> None:
        with self.connect() as db:
            db.execute(
                "INSERT INTO documents (id, filename, media_type, path, size_bytes, page_count, created_at) "
                "VALUES (:id, :filename, :media_type, :path, :size_bytes, :page_count, :created_at)",
                document,
            )
            if enhanced_page_images:
                db.executemany(
                    "INSERT INTO document_page_images "
                    "(document_id, page_index, path, media_type, size_bytes, created_at) "
                    "VALUES (:document_id, :page_index, :path, :media_type, :size_bytes, :created_at)",
                    enhanced_page_images,
                )

    def enhanced_page_dir(self, document_id: str) -> Path:
        return self.upload_dir / f"{document_id}.pages"

    def get_enhanced_page_images(self, document_id: str) -> dict[int, str]:
        with self.connect() as db:
            rows = db.execute(
                "SELECT page_index, path FROM document_page_images "
                "WHERE document_id = ? ORDER BY page_index",
                (document_id,),
            ).fetchall()
        return {int(row["page_index"]): str(row["path"]) for row in rows}

    def get_document(self, document_id: str) -> dict[str, Any] | None:
        with self.connect() as db:
            row = db.execute("SELECT * FROM documents WHERE id = ?", (document_id,)).fetchone()
        return dict(row) if row else None

    def list_documents(self, limit: int = 100) -> list[dict[str, Any]]:
        safe_limit = max(1, min(limit, 500))
        with self.connect() as db:
            rows = db.execute(
                "SELECT * FROM documents ORDER BY created_at DESC LIMIT ?",
                (safe_limit,),
            ).fetchall()
        return [dict(row) for row in rows]

    def save_structure(self, document_id: str, structure: dict[str, Any]) -> None:
        with self.connect() as db:
            db.execute(
                "UPDATE documents SET structure_json = ? WHERE id = ?",
                (json.dumps(structure, ensure_ascii=False), document_id),
            )

    def save_page_override(self, job_id: str, page_index: int, page: dict[str, Any]) -> None:
        with self.connect() as db:
            db.execute(
                "INSERT INTO job_pages (job_id, page_index, status, result_json, error, attempt, updated_at) "
                "VALUES (?, ?, 'completed', ?, NULL, 1, ?) "
                "ON CONFLICT(job_id, page_index) DO UPDATE SET "
                "status = 'completed', result_json = excluded.result_json, error = NULL, updated_at = excluded.updated_at",
                (job_id, page_index, json.dumps(page, ensure_ascii=False), utc_now()),
            )

    def create_job(self, document_id: str, requested_languages: list[str] | None = None) -> str:
        job_id = str(uuid.uuid4())
        now = utc_now()
        languages = ",".join(requested_languages or ["ara"])
        with self.connect() as db:
            db.execute(
                "INSERT INTO jobs (id, document_id, languages, status, progress, stage, created_at, updated_at) "
                "VALUES (?, ?, ?, 'queued', 0, 'queued', ?, ?)",
                (job_id, document_id, languages, now, now),
            )
            page_count = db.execute(
                "SELECT page_count FROM documents WHERE id = ?", (document_id,)
            ).fetchone()[0]
            db.executemany(
                "INSERT INTO job_pages (job_id, page_index, status, updated_at) VALUES (?, ?, 'queued', ?)",
                ((job_id, index, now) for index in range(page_count)),
            )
        return job_id

    def recover_interrupted_jobs(self) -> list[dict[str, Any]]:
        """Move jobs left running by a dead process back to the durable queue."""
        with self.connect() as db:
            db.execute(
                "UPDATE jobs SET status = 'queued', stage = 'recovered', updated_at = ? "
                "WHERE status = 'running'",
                (utc_now(),),
            )
            rows = db.execute(
                "SELECT * FROM jobs WHERE status = 'queued' ORDER BY created_at"
            ).fetchall()
        return [dict(row) for row in rows]

    def claim_next_job(self) -> dict[str, Any] | None:
        """Atomically claim the oldest queued job across workers sharing this SQLite DB."""
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT id FROM jobs WHERE status = 'queued' ORDER BY created_at, id LIMIT 1"
            ).fetchone()
            if row is None:
                return None
            job_id = row["id"]
            updated = db.execute(
                "UPDATE jobs SET status = 'running', stage = 'claimed', updated_at = ? "
                "WHERE id = ? AND status = 'queued'",
                (utc_now(), job_id),
            )
            if updated.rowcount != 1:
                return None
            claimed = db.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
        return dict(claimed) if claimed else None

    def get_page_results(self, job_id: str) -> dict[int, dict[str, Any]]:
        with self.connect() as db:
            rows = db.execute(
                "SELECT * FROM job_pages WHERE job_id = ? ORDER BY page_index", (job_id,)
            ).fetchall()
        results: dict[int, dict[str, Any]] = {}
        for row in rows:
            item = dict(row)
            if item["result_json"]:
                item["result"] = json.loads(item.pop("result_json"))
            else:
                item.pop("result_json", None)
            results[item["page_index"]] = item
        return results

    def get_page_result(self, job_id: str, page_index: int) -> dict[str, Any] | None:
        """Load one checkpoint only; large documents must not hydrate every page in RAM."""
        with self.connect() as db:
            row = db.execute(
                "SELECT * FROM job_pages WHERE job_id = ? AND page_index = ?",
                (job_id, page_index),
            ).fetchone()
        if row is None:
            return None
        item = dict(row)
        if item["result_json"]:
            item["result"] = json.loads(item.pop("result_json"))
        else:
            item.pop("result_json", None)
        return item

    def page_error_summary(self, job_id: str) -> tuple[int, list[str]]:
        with self.connect() as db:
            row = db.execute(
                "SELECT COUNT(*) AS total, "
                "SUM(CASE WHEN status = 'failed' THEN 1 ELSE 0 END) AS failed "
                "FROM job_pages WHERE job_id = ?",
                (job_id,),
            ).fetchone()
            errors = db.execute(
                "SELECT error FROM job_pages WHERE job_id = ? AND status = 'failed' "
                "AND error IS NOT NULL ORDER BY page_index LIMIT 20",
                (job_id,),
            ).fetchall()
        return int(row["failed"] or 0), [str(item["error"]) for item in errors]

    def job_page_counts(self, job_id: str) -> dict[str, Any]:
        with self.connect() as db:
            rows = db.execute(
                "SELECT page_index, status FROM job_pages WHERE job_id = ? ORDER BY page_index",
                (job_id,),
            ).fetchall()
        total = len(rows)
        completed = sum(1 for r in rows if r["status"] == "completed")
        failed = sum(1 for r in rows if r["status"] == "failed")
        processing = sum(1 for r in rows if r["status"] == "running")
        remaining = max(0, total - completed - failed)
        return {
            "total_pages": total,
            "completed_pages": completed,
            "processing_pages": processing,
            "failed_pages": failed,
            "remaining_pages": remaining,
        }

    def reset_failed_pages_for_retry(self, job_id: str) -> None:
        with self.connect() as db:
            db.execute(
                "UPDATE job_pages SET status = 'queued', error = NULL, updated_at = ? "
                "WHERE job_id = ? AND status IN ('failed', 'running')",
                (utc_now(), job_id),
            )


    def ensure_job_pages(self, job_id: str, document_id: str) -> None:
        with self.connect() as db:
            page_count = db.execute(
                "SELECT page_count FROM documents WHERE id = ?", (document_id,)
            ).fetchone()[0]
            now = utc_now()
            db.executemany(
                "INSERT OR IGNORE INTO job_pages (job_id, page_index, status, updated_at) "
                "VALUES (?, ?, 'queued', ?)",
                ((job_id, index, now) for index in range(page_count)),
            )

    def save_page_result(
        self,
        job_id: str,
        page_index: int,
        *,
        status: str,
        result: dict[str, Any] | None = None,
        error: str | None = None,
        engine: str | None = None,
        model: str | None = None,
        preprocessing_profile: str | None = None,
        confidence_avg: float | None = None,
    ) -> None:
        with self.connect() as db:
            db.execute(
                "UPDATE job_pages SET status = ?, result_json = ?, error = ?, "
                "engine = ?, model = ?, preprocessing_profile = ?, confidence_avg = ?, "
                "attempt = attempt + 1, updated_at = ? WHERE job_id = ? AND page_index = ?",
                (
                    status,
                    json.dumps(result, ensure_ascii=False) if result is not None else None,
                    error,
                    engine,
                    model,
                    preprocessing_profile,
                    confidence_avg,
                    utc_now(),
                    job_id,
                    page_index,
                ),
            )

    def mark_job_pages_running(self, job_id: str) -> None:
        with self.connect() as db:
            db.execute(
                "UPDATE job_pages SET status = 'running', updated_at = ? "
                "WHERE job_id = ? AND status IN ('queued', 'running')",
                (utc_now(), job_id),
            )

    def set_job_languages(self, job_id: str, requested_languages: list[str]) -> None:
        languages = ",".join(requested_languages or ["ara", "fra", "eng"])
        with self.connect() as db:
            db.execute(
                "UPDATE jobs SET languages = ?, updated_at = ? WHERE id = ?",
                (languages, utc_now(), job_id),
            )

    def update_job(
        self,
        job_id: str,
        *,
        status: str,
        progress: float,
        stage: str,
        error: str | None = None,
        result: dict[str, Any] | None = None,
        engine: str | None = None,
        model: str | None = None,
    ) -> None:
        with self.connect() as db:
            if engine is not None or model is not None:
                db.execute(
                    "UPDATE jobs SET status = ?, progress = ?, stage = ?, error = ?, result_json = ?, "
                    "engine = COALESCE(?, engine), model = COALESCE(?, model), updated_at = ? WHERE id = ?",
                    (
                        status,
                        progress,
                        stage,
                        error,
                        json.dumps(result, ensure_ascii=False) if result is not None else None,
                        engine,
                        model,
                        utc_now(),
                        job_id,
                    ),
                )
            else:
                db.execute(
                    "UPDATE jobs SET status = ?, progress = ?, stage = ?, error = ?, result_json = ?, updated_at = ? WHERE id = ?",
                    (
                        status,
                        progress,
                        stage,
                        error,
                        json.dumps(result, ensure_ascii=False) if result is not None else None,
                        utc_now(),
                        job_id,
                    ),
                )

    def get_job(self, job_id: str) -> dict[str, Any] | None:
        with self.connect() as db:
            row = db.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
        if not row:
            return None
        result = dict(row)
        if result["result_json"]:
            result["result"] = json.loads(result.pop("result_json"))
        else:
            result.pop("result_json", None)
        result.update(self.job_page_counts(job_id))
        return result

    def latest_job_for_document(self, document_id: str) -> dict[str, Any] | None:
        with self.connect() as db:
            row = db.execute(
                "SELECT id FROM jobs WHERE document_id = ? ORDER BY created_at DESC LIMIT 1",
                (document_id,),
            ).fetchone()
        return self.get_job(row["id"]) if row else None

    def pause_job(self, job_id: str) -> bool:
        with self.connect() as db:
            result = db.execute(
                "UPDATE jobs SET status = 'paused', stage = 'paused', updated_at = ? "
                "WHERE id = ? AND status IN ('queued', 'running')",
                (utc_now(), job_id),
            )
        return result.rowcount == 1

    def resume_job(self, job_id: str) -> bool:
        with self.connect() as db:
            result = db.execute(
                "UPDATE jobs SET status = 'queued', stage = 'resumed', error = NULL, updated_at = ? "
                "WHERE id = ? AND status IN ('paused', 'cancelled')",
                (utc_now(), job_id),
            )
        return result.rowcount == 1

    def cancel_job(self, job_id: str) -> bool:
        with self.connect() as db:
            result = db.execute(
                "UPDATE jobs SET status = 'cancelled', stage = 'cancelled', updated_at = ? "
                "WHERE id = ? AND status IN ('queued', 'running', 'paused')",
                (utc_now(), job_id),
            )
        return result.rowcount == 1

    def is_job_cancelled(self, job_id: str) -> bool:
        with self.connect() as db:
            row = db.execute("SELECT status FROM jobs WHERE id = ?", (job_id,)).fetchone()
        return bool(row and row["status"] in {"cancelled", "paused"})

    def delete_document(self, document_id: str) -> dict[str, Any] | None:
        # Keep this check and deletion in one write transaction so a worker
        # cannot claim a queued job between the check and deleting its source.
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT * FROM documents WHERE id = ?", (document_id,)
            ).fetchone()
            if row is None:
                return None
            active = db.execute(
                "SELECT 1 FROM jobs WHERE document_id = ? "
                "AND status IN ('queued', 'running') LIMIT 1",
                (document_id,),
            ).fetchone()
            if active is not None:
                raise DocumentBusyError(
                    "Cancel or wait for active document jobs before deleting this document."
                )
            document = dict(row)
            image_rows = db.execute(
                "SELECT path FROM document_page_images WHERE document_id = ?",
                (document_id,),
            ).fetchall()
            document["enhanced_page_paths"] = [str(item["path"]) for item in image_rows]
            # Child job pages and enhanced-image rows are removed by their
            # foreign keys after PRAGMA foreign_keys has been enabled.
            db.execute("DELETE FROM jobs WHERE document_id = ?", (document_id,))
            db.execute("DELETE FROM documents WHERE id = ?", (document_id,))
        return document


# Arabic/BiDi helpers (contains_arabic, detect_language, detect_direction)
# are imported from .document_intelligence to avoid duplication.

def _bbox_intersection_ratio(
    first: tuple[float, float, float, float],
    second: tuple[float, float, float, float],
) -> float:
    x0 = max(first[0], second[0])
    y0 = max(first[1], second[1])
    x1 = min(first[2], second[2])
    y1 = min(first[3], second[3])
    intersection = max(0.0, x1 - x0) * max(0.0, y1 - y0)
    area = max(0.0, first[2] - first[0]) * max(0.0, first[3] - first[1])
    return intersection / area if area > 0 else 0.0


def table_blocks_from_pdf_page(
    page: pdfplumber.page.Page,
    page_index: int,
    width: float,
    height: float,
    requested: list[str],
) -> list[dict[str, Any]]:
    """Extract digital PDF tables using pdfplumber's line/text strategies.

    This targets machine-generated PDFs. It is not scanned-image table OCR.
    """
    line_settings = {
        "vertical_strategy": "lines",
        "horizontal_strategy": "lines",
        "snap_tolerance": 5,
        "join_tolerance": 5,
        "intersection_tolerance": 5,
    }
    tables = page.find_tables(table_settings=line_settings)
    if not tables:
        text_settings = {
            "vertical_strategy": "text",
            "horizontal_strategy": "text",
            "min_words_vertical": 3,
            "min_words_horizontal": 1,
            "intersection_tolerance": 5,
        }
        tables = page.find_tables(table_settings=text_settings)

    blocks: list[dict[str, Any]] = []
    for table in tables:
        extracted = table.extract()
        normalized = TableNormalizer.from_rows(extracted, confidence=1.0)
        if normalized is None:
            continue
        x0, top, x1, bottom = (float(value) for value in table.bbox)
        blocks.append(
            table_element_or_unknown(
                normalized,
                page_index=page_index,
                bbox=[x0 / width, top / height, x1 / width, bottom / height],
                requested=requested,
                source="digital_pdf_table",
                engine_version="pdfplumber-digital-v1",
                confidence=1.0,
            )
        )
    return blocks


def text_blocks_from_pdf_page(
    page: pdfplumber.page.Page,
    page_index: int,
    width: float,
    height: float,
    requested: list[str],
    excluded_regions: list[tuple[float, float, float, float]] | None = None,
) -> list[dict[str, Any]]:
    blocks: list[dict[str, Any]] = []
    excluded_regions = excluded_regions or []
    for line in page.extract_text_lines(strip=True, return_chars=True):
        text = str(line.get("text") or "").strip()
        if not text:
            continue
        x0 = float(line.get("x0", 0))
        top = float(line.get("top", 0))
        x1 = float(line.get("x1", width))
        bottom = float(line.get("bottom", height))
        line_bbox = (x0, top, x1, bottom)
        if any(_bbox_intersection_ratio(line_bbox, region) >= 0.5 for region in excluded_regions):
            continue
        chars = line.get("chars") or []
        font_size = max(
            (float(char.get("size", 12)) for char in chars),
            default=12.0,
        )
        language = detect_language(text, requested)
        blocks.append(
            {
                "id": str(uuid.uuid4()),
                "page_index": page_index,
                "type": "heading" if font_size >= 18 else "paragraph",
                "text": text,
                "original_text": text,
                "language": language,
                "direction": detect_direction(text),
                "confidence": 1.0,
                "reading_order": len(blocks),
                "bbox": [x0 / width, top / height, x1 / width, bottom / height],
                "source": "digital_pdf_text",
            }
        )
    return blocks


def extract_digital_pdf_page_blocks(
    page: pdfplumber.page.Page,
    page_index: int,
    width: float,
    height: float,
    requested: list[str],
) -> list[dict[str, Any]]:
    tables = table_blocks_from_pdf_page(page, page_index, width, height, requested)
    excluded_regions = [
        (
            block["bbox"][0] * width,
            block["bbox"][1] * height,
            block["bbox"][2] * width,
            block["bbox"][3] * height,
        )
        for block in tables
    ]
    blocks = text_blocks_from_pdf_page(
        page, page_index, width, height, requested, excluded_regions
    ) + tables
    blocks.sort(
        key=lambda block: (
            block["bbox"][1],
            -block["bbox"][0] if block["direction"] == "rtl" else block["bbox"][0],
        )
    )
    for order, block in enumerate(blocks):
        block["reading_order"] = order
    return blocks


def render_pdf_page(
    pdf: pdfium.PdfDocument,
    page_index: int,
    scale: float = 2.0,
) -> Image.Image:
    """Render one PDF page into an RGB Pillow image with explicit native cleanup."""
    page = pdf[page_index]
    try:
        bitmap = page.render(scale=scale)
        try:
            return bitmap.to_pil().convert("RGB")
        finally:
            bitmap.close()
    finally:
        page.close()


def load_enhanced_page_image(path: str | Path) -> Image.Image:
    """Load a validated Android enhancement as an independent RGB image."""
    with Image.open(path) as image:
        image.load()
        return image.convert("RGB")


def ocr_image(image: Image.Image, page_index: int, requested: list[str]) -> list[dict[str, Any]]:
    """Run the configured OCR dispatcher and return Schema v2-compatible elements."""
    analysis = OCR_DISPATCHER.analyze_page(image, page_index, requested)
    return analysis.elements


_DEFAULT_OCR_IMAGE = ocr_image


def _run_page_ocr(image: Image.Image, page_index: int, requested: list[str]) -> PageAnalysis:
    """Use full PageAnalysis from OCR_DISPATCHER unless tests monkeypatched ocr_image."""
    if ocr_image is _DEFAULT_OCR_IMAGE:
        return OCR_DISPATCHER.analyze_page(image, page_index, requested)
    elements = ocr_image(image, page_index, requested)
    confs = [float(el.get("confidence", 0.0)) for el in elements if isinstance(el, dict)]
    avg_conf = round(sum(confs) / len(confs), 4) if confs else 0.0
    source = str(elements[0].get("source") or "custom_ocr") if elements else "custom_ocr"
    return PageAnalysis(
        engine=source,
        engine_version="custom-override",
        source=source,
        elements=elements,
        confidence_avg=avg_conf,
        preprocessing_profile={"name": "custom_override"},
    )


def analyze_document(store: Store, document_id: str, job_id: str, requested_languages: list[str]) -> None:
    """Analyze one page at a time and persist checkpoints without retaining a long PDF in RAM."""
    document = store.get_document(document_id)
    if document is None:
        store.update_job(job_id, status="failed", progress=0, stage="ingest", error="Document not found.")
        return
    try:
        store.update_job(job_id, status="running", progress=0.02, stage="inspect")
        store.ensure_job_pages(job_id, document_id)
        path = Path(document["path"])
        enhanced_page_images = store.get_enhanced_page_images(document_id)
        total_pages = int(document["page_count"])
        # Keep inline results only for small documents to preserve the legacy API contract.
        # Long documents keep page payloads solely in SQLite checkpoints and expose page APIs.
        inline_pages: list[dict[str, Any]] | None = [] if total_pages <= 20 else None

        if document["media_type"] == "application/pdf":
            with pdfplumber.open(path) as pdf:
                if not pdf.doc.is_extractable:
                    raise ValueError("Password-protected or non-extractable PDFs are not supported.")
                render_pdf = pdfium.PdfDocument(str(path))
                try:
                    for index, page in enumerate(pdf.pages):
                        if store.is_job_cancelled(job_id):
                            page.close()
                            return
                        checkpoint = store.get_page_result(job_id, index)
                        if checkpoint and checkpoint["status"] == "completed" and checkpoint.get("result"):
                            if inline_pages is not None:
                                inline_pages.append(checkpoint["result"])
                            store.update_job(
                                job_id,
                                status="running",
                                progress=0.05 + 0.9 * (index + 1) / max(total_pages, 1),
                                stage=f"page:{index + 1}/{total_pages} (restored)",
                            )
                            page.close()
                            continue
                        try:
                            width, height = float(page.width), float(page.height)
                            text_blocks = extract_digital_pdf_page_blocks(
                                page, index, width, height, requested_languages
                            )
                            non_table_characters = sum(
                                len(block.get("text", ""))
                                for block in text_blocks
                                if block.get("type") != "table"
                            )
                            table_characters = sum(
                                len(cell)
                                for block in text_blocks
                                for row in (block.get("table_data") or {}).get("rows", [])
                                for cell in row
                            )
                            extracted_characters = non_table_characters + table_characters
                            has_native_table = any(block["type"] == "table" for block in text_blocks)
                            if extracted_characters < 12 and not has_native_table:
                                enhanced_path = enhanced_page_images.get(index)
                                image: Image.Image | None = None
                                if enhanced_path and Path(enhanced_path).is_file():
                                    # Prefer the image already enhanced on Android. If it
                                    # was removed/corrupted after upload, fall back to a
                                    # fresh PDFium render instead of failing the page.
                                    try:
                                        image = load_enhanced_page_image(enhanced_path)
                                    except Exception:
                                        image = None
                                if image is None:
                                    scale = compute_render_scale(width, height, target_dpi=TARGET_DPI)
                                    image = render_pdf_page(render_pdf, index, scale=scale)
                                try:
                                    analysis = _run_page_ocr(image, index, requested_languages)
                                finally:
                                    image.close()
                                page_result = build_schema_v2_page(
                                    page_index=index,
                                    width=width,
                                    height=height,
                                    elements=analysis.elements,
                                    source=analysis.source,
                                    engine=analysis.engine,
                                    engine_version=analysis.engine_version,
                                    preprocessing_profile=analysis.preprocessing_profile,
                                    rotation=analysis.rotation,
                                    warnings=analysis.warnings,
                                )
                                page_engine = analysis.engine
                                page_model = analysis.engine_version
                                page_profile = str(analysis.preprocessing_profile.get("name") or "")
                                page_conf = analysis.confidence_avg
                            else:
                                page_source = (
                                    "digital_pdf_table"
                                    if has_native_table and non_table_characters == 0
                                    else "digital_pdf_text"
                                )
                                page_result = build_schema_v2_page(
                                    page_index=index,
                                    width=width,
                                    height=height,
                                    elements=text_blocks,
                                    source=page_source,
                                    engine="pdfplumber",
                                    engine_version="pdfplumber-digital-v1",
                                    preprocessing_profile={"name": "digital_vector"},
                                )
                                page_engine = "pdfplumber"
                                page_model = "pdfplumber-digital-v1"
                                page_profile = "digital_vector"
                                page_conf = float(page_result.get("confidence_avg") or 1.0)
                            store.save_page_result(
                                job_id,
                                index,
                                status="completed",
                                result=page_result,
                                engine=page_engine,
                                model=page_model,
                                preprocessing_profile=page_profile,
                                confidence_avg=page_conf,
                            )
                        except Exception as page_error:
                            page_result = build_schema_v2_page(
                                page_index=index,
                                width=float(page.width),
                                height=float(page.height),
                                elements=[],
                                source="unprocessed",
                                engine="none",
                                engine_version="none",
                                error=str(page_error),
                            )
                            store.save_page_result(
                                job_id,
                                index,
                                status="failed",
                                result=page_result,
                                error=str(page_error),
                                engine="none",
                                model="none",
                                preprocessing_profile=None,
                                confidence_avg=0.0,
                            )
                        if inline_pages is not None:
                            inline_pages.append(strip_page_to_schema_v1(page_result))
                        store.update_job(
                            job_id,
                            status="running",
                            progress=0.05 + 0.9 * (index + 1) / max(total_pages, 1),
                            stage=f"page:{index + 1}/{total_pages}",
                        )
                        # pdfplumber caches parsed layout/character objects on each Page.
                        # Release them immediately so memory does not grow with page count.
                        page.close()
                finally:
                    render_pdf.close()
        else:
            if store.is_job_cancelled(job_id):
                return
            checkpoint = store.get_page_result(job_id, 0)
            if checkpoint and checkpoint["status"] == "completed" and checkpoint.get("result"):
                page_result = checkpoint["result"]
            else:
                enhanced_path = enhanced_page_images.get(0)
                image: Image.Image | None = None
                if enhanced_path and Path(enhanced_path).is_file():
                    try:
                        image = load_enhanced_page_image(enhanced_path)
                    except Exception:
                        image = None
                if image is None:
                    with Image.open(path) as original_image:
                        original_image.load()
                        image = original_image.convert("RGB")
                try:
                    width, height = image.size
                    analysis = _run_page_ocr(image, 0, requested_languages)
                finally:
                    image.close()
                page_result = build_schema_v2_page(
                    page_index=0,
                    width=width,
                    height=height,
                    elements=analysis.elements,
                    source=analysis.source,
                    engine=analysis.engine,
                    engine_version=analysis.engine_version,
                    preprocessing_profile=analysis.preprocessing_profile,
                    rotation=analysis.rotation,
                    warnings=analysis.warnings,
                )
                store.save_page_result(
                    job_id,
                    0,
                    status="completed",
                    result=page_result,
                    engine=analysis.engine,
                    model=analysis.engine_version,
                    preprocessing_profile=str(analysis.preprocessing_profile.get("name") or ""),
                    confidence_avg=analysis.confidence_avg,
                )
            if inline_pages is not None:
                inline_pages.append(strip_page_to_schema_v1(page_result))
            store.update_job(job_id, status="running", progress=0.95, stage="page:1/1")

        if store.is_job_cancelled(job_id):
            return
        failed_count, page_errors = store.page_error_summary(job_id)
        structure = {
            "schema_version": "1.0",
            "document_id": document_id,
            "source_filename": document["filename"],
            "page_count": total_pages,
            "job_id": job_id,
            "pages": inline_pages if inline_pages is not None else [],
            "pages_paged": inline_pages is None,
        }
        store.save_structure(document_id, structure)
        primary_engine = OCR_DISPATCHER.select_primary()
        job_engine = primary_engine.name if primary_engine else "digital_pdf_only"
        job_model = primary_engine.version if primary_engine else "pdfplumber-digital-v1"
        if failed_count == total_pages:
            store.update_job(
                job_id, status="failed", progress=1.0, stage="failed",
                error="; ".join(page_errors), result=structure,
                engine=job_engine, model=job_model,
            )
        else:
            store.update_job(
                job_id,
                status="completed" if failed_count == 0 else "completed_with_errors",
                progress=1.0,
                stage="complete",
                error="; ".join(page_errors) if page_errors else None,
                result=structure,
                engine=job_engine, model=job_model,
            )
    except Exception as error:
        store.update_job(job_id, status="failed", progress=1.0, stage="failed", error=str(error))

def public_document(document: dict[str, Any]) -> dict[str, Any]:
    return {
        "id": document["id"],
        "filename": document["filename"],
        "media_type": document["media_type"],
        "size_bytes": document["size_bytes"],
        "page_count": document["page_count"],
        "created_at": document["created_at"],
        "has_structure": bool(document.get("structure_json")),
    }


def create_app(data_dir: Path | None = None) -> FastAPI:
    async def lifespan(app: FastAPI):
        # Recover jobs left behind by the previous process before accepting work.
        app.state.store.recover_interrupted_jobs()

        async def run_queue() -> None:
            while True:
                job = await asyncio.to_thread(app.state.store.claim_next_job)
                if job is None:
                    await asyncio.sleep(0.4)
                    continue
                requested = [
                    part.strip().lower()
                    for part in str(job.get("languages") or "ara").split(",")
                    if part.strip().lower() in SUPPORTED_OCR_LANGUAGES
                ] or ["ara", "fra", "eng"]
                try:
                    await asyncio.to_thread(
                        analyze_document,
                        app.state.store,
                        job["document_id"],
                        job["id"],
                        requested,
                    )
                except Exception as error:
                    app.state.store.update_job(
                        job["id"],
                        status="failed",
                        progress=0,
                        stage="worker_failed",
                        error=f"Worker failed: {error}",
                    )

        worker = asyncio.create_task(run_queue(), name="paper-sqlite-job-worker")
        app.state.job_worker_task = worker
        try:
            yield
        finally:
            worker.cancel()
            try:
                await worker
            except asyncio.CancelledError:
                pass

    app = FastAPI(title="Paper Document API", version="0.1.0", lifespan=lifespan)
    app.state.store = Store(data_dir or Path(os.getenv("PAPER_DATA_DIR", "./data")))

    @app.middleware("http")
    async def require_api_token(request: Request, call_next):
        configured_token = os.getenv("PAPER_API_TOKEN", "").strip()
        auth_required = os.getenv("PAPER_REQUIRE_AUTH", "1").lower() in {"1", "true", "yes"}
        public_paths = {"/health", "/ready", "/docs", "/openapi.json", "/redoc"}
        if request.url.path not in public_paths and (configured_token or auth_required):
            if not configured_token:
                return JSONResponse(
                    status_code=500,
                    content={"detail": "PAPER_API_TOKEN must be configured when authentication is required."},
                )
            authorization = request.headers.get("authorization", "")
            scheme, _, presented = authorization.partition(" ")
            if scheme.lower() != "bearer" or not hmac.compare_digest(presented, configured_token):
                return JSONResponse(status_code=401, content={"detail": "Authentication required."})
        return await call_next(request)

    @app.get("/health")
    def health() -> dict[str, str]:
        return {"status": "ok", "service": "paper-document-api"}

    @app.get("/ready")
    def ready() -> dict[str, Any]:
        try:
            with app.state.store.connect() as db:
                db.execute("SELECT 1").fetchone()
        except sqlite3.Error as exc:
            raise HTTPException(status_code=503, detail="Database is not ready.") from exc
        engine_status = OCR_DISPATCHER.status_report()
        return {
            "status": "ready",
            "database": "ok",
            "ocr_engine": engine_status["active_primary"],
            "ready_for_scanned_ocr": engine_status["ready_for_scanned_ocr"],
        }

    @app.get("/engines")
    def engines() -> dict[str, Any]:
        return OCR_DISPATCHER.status_report()

    @app.get("/session")
    def session() -> dict[str, bool]:
        # This route is intentionally protected by the Bearer middleware.
        # Clients use it to verify configured credentials, not just liveness.
        return {"authenticated": True}

    @app.post("/documents", status_code=201)
    async def upload_document(
        file: UploadFile = File(...),
        enhanced_pages: list[UploadFile] | None = File(default=None),
    ) -> dict[str, Any]:
        document_id = str(uuid.uuid4())
        temp_path = app.state.store.upload_dir / f"{document_id}.upload"
        final_path: Path | None = None
        enhanced_dir = app.state.store.enhanced_page_dir(document_id)
        enhanced_records: list[dict[str, Any]] = []
        enhanced_total_bytes = 0
        size = 0
        try:
            with temp_path.open("wb") as target:
                while chunk := await file.read(1024 * 1024):
                    size += len(chunk)
                    if size > MAX_UPLOAD_BYTES:
                        raise HTTPException(status_code=413, detail="File exceeds the configured upload limit.")
                    target.write(chunk)
            with temp_path.open("rb") as source:
                header = source.read(16)

            if header.startswith(b"%PDF-"):
                media_type, suffix = "application/pdf", ".pdf"
                try:
                    with pdfplumber.open(temp_path) as pdf:
                        if not pdf.doc.is_extractable:
                            raise HTTPException(
                                status_code=422,
                                detail="Password-protected or non-extractable PDFs are not supported.",
                            )
                        page_count = len(pdf.pages)
                except HTTPException:
                    raise
                except Exception as exc:
                    raise HTTPException(status_code=422, detail="PDF is damaged or cannot be opened.") from exc
                if page_count < 1 or page_count > MAX_PAGES:
                    raise HTTPException(status_code=422, detail=f"PDF page count must be between 1 and {MAX_PAGES}.")
            elif header.startswith(b"\x89PNG\r\n\x1a\n") or header.startswith(b"\xff\xd8\xff") or header[:4] in {b"II*\x00", b"MM\x00*"}:
                media_type, suffix = "image/*", ".img"
                try:
                    with Image.open(temp_path) as image:
                        image.verify()
                    with Image.open(temp_path) as image:
                        image.load()
                        page_count = 1
                except Exception as exc:
                    raise HTTPException(status_code=422, detail="Image is damaged or unsupported.") from exc
                file_extension = Path(file.filename or "").suffix.lower()
                if file_extension not in SUPPORTED_IMAGE_SUFFIXES:
                    file_extension = ".png" if header.startswith(b"\x89PNG") else ".jpg"
                suffix = file_extension
            else:
                raise HTTPException(status_code=415, detail="Only valid PDF, PNG, JPEG, and TIFF files are supported.")

            seen_page_indices: set[int] = set()
            for enhanced_upload in enhanced_pages or []:
                safe_name = Path(enhanced_upload.filename or "").name
                match = re.fullmatch(r"page_(\d+)\.(png|jpg|jpeg)", safe_name, flags=re.IGNORECASE)
                if match is None:
                    raise HTTPException(
                        status_code=422,
                        detail="Enhanced page images must be named page_<index>.png or page_<index>.jpg.",
                    )
                page_index = int(match.group(1))
                if page_index < 0 or page_index >= page_count:
                    raise HTTPException(status_code=422, detail="Enhanced page index is outside the document.")
                if page_index in seen_page_indices:
                    raise HTTPException(status_code=422, detail="Duplicate enhanced page index.")
                seen_page_indices.add(page_index)

                image_suffix = Path(safe_name).suffix.lower()
                image_temp = enhanced_dir / f".page_{page_index}.upload"
                image_path = enhanced_dir / f"page_{page_index}{image_suffix}"
                enhanced_dir.mkdir(parents=True, exist_ok=True)
                image_size = 0
                with image_temp.open("wb") as target:
                    while chunk := await enhanced_upload.read(1024 * 1024):
                        image_size += len(chunk)
                        enhanced_total_bytes += len(chunk)
                        if enhanced_total_bytes > MAX_ENHANCED_UPLOAD_BYTES:
                            raise HTTPException(
                                status_code=413,
                                detail="Enhanced page images exceed the configured total upload limit.",
                            )
                        target.write(chunk)

                with image_temp.open("rb") as source:
                    image_header = source.read(16)
                is_png = image_header.startswith(b"\x89PNG\r\n\x1a\n")
                is_jpeg = image_header.startswith(b"\xff\xd8\xff")
                if not ((image_suffix == ".png" and is_png) or (image_suffix in {".jpg", ".jpeg"} and is_jpeg)):
                    raise HTTPException(
                        status_code=415,
                        detail="Enhanced page image content does not match its PNG/JPEG extension.",
                    )
                try:
                    with Image.open(image_temp) as image:
                        image.verify()
                    with Image.open(image_temp) as image:
                        image.load()
                        if image.width < 1 or image.height < 1:
                            raise ValueError("Empty image dimensions.")
                except Exception as exc:
                    raise HTTPException(status_code=422, detail="Enhanced page image is damaged or unsupported.") from exc

                image_temp.replace(image_path)
                enhanced_records.append(
                    {
                        "document_id": document_id,
                        "page_index": page_index,
                        "path": str(image_path),
                        "media_type": "image/png" if image_suffix == ".png" else "image/jpeg",
                        "size_bytes": image_size,
                        "created_at": utc_now(),
                    }
                )

            final_path = app.state.store.upload_dir / f"{document_id}{suffix}"
            temp_path.replace(final_path)
            record = {
                "id": document_id,
                "filename": Path(file.filename or f"document{suffix}").name[:255],
                "media_type": media_type,
                "path": str(final_path),
                "size_bytes": size,
                "page_count": page_count,
                "created_at": utc_now(),
            }
            app.state.store.add_document(record, enhanced_records)
            return public_document(record)
        except HTTPException:
            temp_path.unlink(missing_ok=True)
            if final_path is not None:
                final_path.unlink(missing_ok=True)
            shutil.rmtree(enhanced_dir, ignore_errors=True)
            raise
        except Exception as exc:
            temp_path.unlink(missing_ok=True)
            if final_path is not None:
                final_path.unlink(missing_ok=True)
            shutil.rmtree(enhanced_dir, ignore_errors=True)
            raise HTTPException(status_code=500, detail="Could not safely store the uploaded document.") from exc
        finally:
            await file.close()
            for enhanced_upload in enhanced_pages or []:
                await enhanced_upload.close()

    @app.get("/documents")
    def list_documents(limit: int = 100) -> list[dict[str, Any]]:
        return [public_document(doc) for doc in app.state.store.list_documents(limit)]

    @app.get("/documents/{document_id}")
    def get_document(document_id: str) -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        return public_document(document)

    @app.post("/documents/{document_id}/analyze", status_code=202)
    def analyze(document_id: str, languages: str = "ara") -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        latest = app.state.store.latest_job_for_document(document_id)
        if latest and latest["status"] in {"queued", "running", "paused", "completed", "completed_with_errors"}:
            return latest
        requested = [part.strip().lower() for part in languages.split(",") if part.strip().lower() in SUPPORTED_OCR_LANGUAGES]
        requested = requested[:3] or ["ara"]
        job_id = app.state.store.create_job(document_id, requested)
        return app.state.store.get_job(job_id) or {"id": job_id, "status": "queued"}

    @app.get("/jobs/{job_id}")
    def get_job(job_id: str) -> dict[str, Any]:
        job = app.state.store.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found.")
        return job

    @app.post("/jobs/{job_id}/retry", status_code=202)
    def retry_job(job_id: str, languages: str = "ara") -> dict[str, Any]:
        job = app.state.store.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found.")
        if job["status"] not in {"failed", "completed_with_errors", "paused", "cancelled"}:
            raise HTTPException(status_code=409, detail="Only failed, paused, or cancelled jobs can be retried.")
        requested = [part.strip().lower() for part in languages.split(",") if part.strip().lower() in SUPPORTED_OCR_LANGUAGES]
        requested = requested[:3] or ["ara"]
        app.state.store.set_job_languages(job_id, requested)
        # Preserve completed page checkpoints; only re-queue incomplete/failed pages.
        app.state.store.reset_failed_pages_for_retry(job_id)
        counts = app.state.store.job_page_counts(job_id)
        total = max(int(counts["total_pages"]), 1)
        restored_progress = round(int(counts["completed_pages"]) / total, 4)
        app.state.store.update_job(
            job_id,
            status="queued",
            progress=restored_progress,
            stage="resumed" if counts["completed_pages"] > 0 else "queued",
            error=None,
            result=None,
        )
        return app.state.store.get_job(job_id) or job

    @app.post("/jobs/{job_id}/pause", status_code=202)
    def pause_job(job_id: str) -> dict[str, Any]:
        job = app.state.store.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found.")
        if job["status"] not in {"queued", "running"}:
            raise HTTPException(status_code=409, detail="Only queued or running jobs can be paused.")
        app.state.store.pause_job(job_id)
        return app.state.store.get_job(job_id) or job

    @app.post("/jobs/{job_id}/resume", status_code=202)
    def resume_job(job_id: str) -> dict[str, Any]:
        job = app.state.store.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found.")
        if job["status"] not in {"paused", "cancelled"}:
            raise HTTPException(status_code=409, detail="Only paused or cancelled jobs can be resumed.")
        app.state.store.reset_failed_pages_for_retry(job_id)
        app.state.store.resume_job(job_id)
        return app.state.store.get_job(job_id) or job

    @app.post("/jobs/{job_id}/cancel", status_code=202)
    def cancel_job(job_id: str) -> dict[str, Any]:
        job = app.state.store.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found.")
        if job["status"] not in {"queued", "running", "paused"}:
            raise HTTPException(status_code=409, detail="Only queued, running, or paused jobs can be cancelled.")
        app.state.store.cancel_job(job_id)
        return app.state.store.get_job(job_id) or job

    @app.get("/documents/{document_id}/structure/manifest")
    def get_structure_manifest(document_id: str, schema: str = "1") -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        if not document["structure_json"]:
            raise HTTPException(status_code=409, detail="Document has not been analyzed yet.")
        structure = json.loads(document["structure_json"])
        structure["schema_version"] = SCHEMA_VERSION_V2 if str(schema) == "2" else SCHEMA_VERSION_V1
        structure["pages"] = []
        structure["pages_paged"] = True
        return structure

    @app.get("/documents/{document_id}/pages/{page_index}")
    def get_structure_page(document_id: str, page_index: int, schema: str = "1") -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        if not document["structure_json"]:
            raise HTTPException(status_code=409, detail="Document has not been analyzed yet.")
        structure = json.loads(document["structure_json"])
        if page_index < 0 or page_index >= int(structure.get("page_count", 0)):
            raise HTTPException(status_code=404, detail="Page not found.")
        job_id = structure.get("job_id")
        if not job_id:
            page = (structure.get("pages") or [])
            found = next((item for item in page if item.get("page_index") == page_index), None)
        else:
            checkpoint = app.state.store.get_page_result(job_id, page_index)
            found = checkpoint.get("result") if checkpoint else None
        if found is None:
            raise HTTPException(status_code=404, detail="Page result not found.")
        if str(schema) == "2":
            return upgrade_page_to_schema_v2(found)
        return strip_page_to_schema_v1(found)

    @app.get("/documents/{document_id}/structure")
    def get_structure(document_id: str, schema: str = "1") -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        if not document["structure_json"]:
            raise HTTPException(status_code=409, detail="Document has not been analyzed yet.")
        structure = json.loads(document["structure_json"])
        if structure.get("pages_paged") and structure.get("job_id"):
            raw_pages = [
                (app.state.store.get_page_result(structure["job_id"], index) or {}).get("result")
                for index in range(int(structure["page_count"]))
            ]
            pages = [page for page in raw_pages if page is not None]
        else:
            pages = structure.get("pages") or []
        if str(schema) == "2":
            structure["schema_version"] = SCHEMA_VERSION_V2
            structure["pages"] = [upgrade_page_to_schema_v2(p) for p in pages]
        else:
            structure["schema_version"] = SCHEMA_VERSION_V1
            structure["pages"] = [strip_page_to_schema_v1(p) for p in pages]
        return structure

    @app.get("/documents/{document_id}/export")
    def export_document(document_id: str, format: str = "html") -> Response:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        if not document["structure_json"]:
            raise HTTPException(status_code=409, detail="Document has not been analyzed yet.")
        structure = json.loads(document["structure_json"])
        if structure.get("pages_paged") and structure.get("job_id"):
            raw_pages = [
                (app.state.store.get_page_result(structure["job_id"], index) or {}).get("result")
                for index in range(int(structure["page_count"]))
            ]
            pages = [page for page in raw_pages if page is not None]
        else:
            pages = structure.get("pages") or []
        fmt = format.strip().lower()
        if fmt == "html":
            return Response(
                content=reconstruct_html(document, pages),
                media_type="text/html; charset=utf-8",
            )
        if fmt in {"md", "markdown"}:
            return PlainTextResponse(
                content=reconstruct_markdown(document, pages),
                media_type="text/markdown; charset=utf-8",
            )
        if fmt == "json":
            return Response(
                content=reconstruct_json(document, pages),
                media_type="application/json; charset=utf-8",
            )
        raise HTTPException(status_code=422, detail="Supported export formats: html, md, json.")

    @app.put("/documents/{document_id}/structure")
    def update_structure(document_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        document = app.state.store.get_document(document_id)
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        pages = payload.get("pages")
        if not isinstance(pages, list):
            raise HTTPException(status_code=422, detail="Payload must include a 'pages' list.")
        existing = json.loads(document["structure_json"]) if document["structure_json"] else {}
        job_id = existing.get("job_id")
        page_count = int(document["page_count"])
        for page in pages:
            if not isinstance(page, dict) or not isinstance(page.get("page_index"), int):
                raise HTTPException(status_code=422, detail="Each page must include an integer 'page_index'.")
            idx = page["page_index"]
            if idx < 0 or idx >= page_count:
                raise HTTPException(status_code=422, detail=f"Page index {idx} is outside document bounds.")
            if job_id:
                app.state.store.save_page_override(job_id, idx, page)
        updated = {
            "schema_version": str(payload.get("schema_version") or existing.get("schema_version") or "1.0"),
            "document_id": document_id,
            "source_filename": document["filename"],
            "page_count": page_count,
            "job_id": job_id,
            "pages": [] if existing.get("pages_paged") and job_id else pages,
            "pages_paged": bool(existing.get("pages_paged") and job_id),
        }
        app.state.store.save_structure(document_id, updated)
        return updated

    @app.delete("/documents/{document_id}", status_code=204)
    def delete_document(document_id: str) -> Response:
        try:
            document = app.state.store.delete_document(document_id)
        except DocumentBusyError as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        if document is None:
            raise HTTPException(status_code=404, detail="Document not found.")
        Path(document["path"]).unlink(missing_ok=True)
        for image_path in document.get("enhanced_page_paths", []):
            Path(image_path).unlink(missing_ok=True)
        shutil.rmtree(app.state.store.enhanced_page_dir(document_id), ignore_errors=True)
        return Response(status_code=204)

    # Versioned aliases are the supported contract for new clients. Legacy routes
    # remain available so existing builds do not break during migration.
    versioned_routes = [
        ("/v1/session", session, ["GET"], 200),
        ("/v1/engines", engines, ["GET"], 200),
        ("/v1/documents", list_documents, ["GET"], 200),
        ("/v1/documents", upload_document, ["POST"], 201),
        ("/v1/documents/{document_id}", get_document, ["GET"], 200),
        ("/v1/documents/{document_id}/analysis-jobs", analyze, ["POST"], 202),
        ("/v1/jobs/{job_id}", get_job, ["GET"], 200),
        ("/v1/jobs/{job_id}/retry", retry_job, ["POST"], 202),
        ("/v1/jobs/{job_id}/pause", pause_job, ["POST"], 202),
        ("/v1/jobs/{job_id}/resume", resume_job, ["POST"], 202),
        ("/v1/jobs/{job_id}/cancel", cancel_job, ["POST"], 202),
        ("/v1/documents/{document_id}/structure", get_structure, ["GET"], 200),
        ("/v1/documents/{document_id}/structure", update_structure, ["PUT"], 200),
        ("/v1/documents/{document_id}/structure/manifest", get_structure_manifest, ["GET"], 200),
        ("/v1/documents/{document_id}/pages/{page_index}", get_structure_page, ["GET"], 200),
        ("/v1/documents/{document_id}/export", export_document, ["GET"], 200),
        ("/v1/documents/{document_id}", delete_document, ["DELETE"], 204),
    ]
    for path, endpoint, methods, status_code in versioned_routes:
        app.add_api_route(path, endpoint, methods=methods, status_code=status_code)

    return app


app = create_app()
