from io import BytesIO
from pathlib import Path
from io import BytesIO
import shutil
import time

import pytest
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas
from PIL import Image, ImageDraw, ImageFont
from fastapi.testclient import TestClient

import app.main as backend_main
from app.main import analyze_document, create_app, detect_direction, detect_language, ocr_image


@pytest.fixture(autouse=True)
def disable_auth_for_unconfigured_test_clients(monkeypatch: pytest.MonkeyPatch) -> None:
    """Keep tests explicit while production defaults to fail-closed auth."""
    monkeypatch.delenv("PAPER_API_TOKEN", raising=False)
    monkeypatch.setenv("PAPER_REQUIRE_AUTH", "0")


def make_digital_pdf(path: Path, text: str) -> None:
    page_width, page_height = A4
    pdf = canvas.Canvas(str(path), pagesize=A4)
    pdf.setFont("Helvetica", 14)
    pdf.drawString(72, page_height - 100, text)
    pdf.save()


def wait_for_job(client: TestClient, job_id: str, timeout_seconds: float = 15.0) -> dict:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        response = client.get(f"/jobs/{job_id}")
        assert response.status_code == 200, response.text
        job = response.json()
        if job["status"] in {"completed", "completed_with_errors", "failed", "cancelled"}:
            return job
        time.sleep(0.05)
    raise AssertionError(f"Job {job_id} did not finish within {timeout_seconds}s")


def test_new_analysis_jobs_default_to_arabic_ocr(tmp_path: Path) -> None:
    source = tmp_path / "arabic-default.pdf"
    make_digital_pdf(source, "Arabic-first OCR configuration.")
    app = create_app(tmp_path / "server-data")
    client = TestClient(app)
    with source.open("rb") as pdf_file:
        uploaded = client.post(
            "/v1/documents",
            files={"file": ("arabic-default.pdf", pdf_file, "application/pdf")},
        )
    assert uploaded.status_code == 201, uploaded.text
    job_id = app.state.store.create_job(uploaded.json()["id"])
    job = app.state.store.get_job(job_id)
    assert job is not None
    assert job["languages"] == "ara"


def test_language_detection_avoids_guessing_ambiguous_latin_text() -> None:
    requested = ["ara", "fra", "eng"]
    assert detect_language("مرحبا بالعالم", requested) == "ar"
    assert detect_language("Bonjour, été", requested) == "fr"
    assert detect_language("Hello world", ["eng"]) == "en"
    assert detect_language("Bonjour", ["fra"]) == "fr"
    assert detect_language("Hello world", requested) == "und"


def test_bidirectional_direction_uses_first_strong_character_for_mixed_lines() -> None:
    assert detect_direction("رقم الملف: AB-2026") == "rtl"
    assert detect_direction("Invoice رقم 23") == "ltr"
    assert detect_direction("«مرحبا»") == "rtl"


def test_upload_analyze_and_fetch_real_pdf_text(tmp_path: Path) -> None:
    source = tmp_path / "sample.pdf"
    expected = "A real digital paragraph for extraction 2026."
    make_digital_pdf(source, expected)

    with TestClient(create_app(tmp_path / "server-data")) as client:
        with source.open("rb") as pdf:
            response = client.post("/documents", files={"file": ("sample.pdf", pdf, "application/pdf")})
        assert response.status_code == 201, response.text
        document = response.json()
        assert document["page_count"] == 1

        started = client.post(f"/documents/{document['id']}/analyze")
        assert started.status_code == 202, started.text
        job_id = started.json()["id"]
        job = wait_for_job(client, job_id)
        assert job["status"] == "completed"
        assert job["progress"] == 1.0

        structure_response = client.get(f"/documents/{document['id']}/structure")
        assert structure_response.status_code == 200, structure_response.text
        blocks = structure_response.json()["pages"][0]["blocks"]
        assert any(block["text"] == expected for block in blocks)
        assert all(block["source"] == "digital_pdf_text" for block in blocks)
        assert not any("placeholder" in block["text"].lower() for block in blocks)


def test_enhanced_android_page_image_is_used_for_scanned_pdf_ocr(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    source = tmp_path / "short-scan.pdf"
    make_digital_pdf(source, "x")

    enhanced_image = Image.new("RGB", (80, 60), (220, 30, 40))
    enhanced_bytes = BytesIO()
    enhanced_image.save(enhanced_bytes, format="PNG")
    enhanced_image.close()
    enhanced_bytes.seek(0)

    observed: dict[str, tuple[int, int, int]] = {}

    def fake_ocr(image: Image.Image, page_index: int, requested: list[str]) -> list[dict]:
        observed["pixel"] = image.convert("RGB").getpixel((0, 0))
        observed["page_index"] = (page_index, len(requested), 1)
        return [{
            "id": "enhanced-image-ocr",
            "page_index": page_index,
            "type": "paragraph",
            "text": "ENHANCED_ANDROID_IMAGE_WAS_USED",
            "original_text": "ENHANCED_ANDROID_IMAGE_WAS_USED",
            "language": "en",
            "direction": "ltr",
            "confidence": 0.99,
            "reading_order": 0,
            "bbox": [0.05, 0.05, 0.8, 0.3],
            "source": "tesseract_ocr",
        }]

    monkeypatch.setattr(backend_main, "ocr_image", fake_ocr)
    app = create_app(tmp_path / "server-data")

    with TestClient(app) as client:
        with source.open("rb") as pdf_file:
            uploaded = client.post(
                "/v1/documents",
                files=[
                    ("file", ("short-scan.pdf", pdf_file, "application/pdf")),
                    ("enhanced_pages", ("page_0.png", enhanced_bytes.getvalue(), "image/png")),
                ],
            )
        assert uploaded.status_code == 201, uploaded.text
        document_id = uploaded.json()["id"]

        enhanced_files = app.state.store.get_enhanced_page_images(document_id)
        assert 0 in enhanced_files
        enhanced_path = Path(enhanced_files[0])
        assert enhanced_path.is_file()

        job = client.post(f"/v1/documents/{document_id}/analysis-jobs?languages=eng")
        assert job.status_code == 202, job.text
        completed = wait_for_job(client, job.json()["id"])
        assert completed["status"] == "completed", completed

        structure = client.get(f"/v1/documents/{document_id}/structure").json()
        blocks = structure["pages"][0]["blocks"]
        assert any(
            block["text"] == "ENHANCED_ANDROID_IMAGE_WAS_USED"
            for block in blocks
        )
        assert observed["pixel"] == (220, 30, 40)
        assert observed["page_index"] == (0, 1, 1)

        deleted = client.delete(f"/v1/documents/{document_id}")
        assert deleted.status_code == 204, deleted.text
        assert not enhanced_path.exists()
        assert not app.state.store.enhanced_page_dir(document_id).exists()


def test_extracts_editable_table_from_digital_pdf(tmp_path: Path) -> None:
    source = tmp_path / "table.pdf"
    page_width, page_height = A4
    pdf = canvas.Canvas(str(source), pagesize=A4)

    verticals = [60, 260, 460]
    horizontals = [120, 160, 200, 240]
    for x in verticals:
        pdf.line(x, page_height - horizontals[0], x, page_height - horizontals[-1])
    for y in horizontals:
        pdf.line(verticals[0], page_height - y, verticals[-1], page_height - y)

    pdf.setFont("Helvetica", 12)
    pdf.drawString(80, page_height - 145, "Item")
    pdf.drawString(280, page_height - 145, "Amount")
    pdf.drawString(80, page_height - 185, "Paper")
    pdf.drawString(280, page_height - 185, "125")
    pdf.drawString(80, page_height - 225, "Service")
    pdf.drawString(280, page_height - 225, "250")
    pdf.save()

    with TestClient(create_app(tmp_path / "server-data")) as client:
        with source.open("rb") as pdf_file:
            uploaded = client.post(
                "/v1/documents",
                files={"file": ("table.pdf", pdf_file, "application/pdf")},
            )
        assert uploaded.status_code == 201, uploaded.text

        document_id = uploaded.json()["id"]
        job = client.post(f"/v1/documents/{document_id}/analysis-jobs").json()
        completed = wait_for_job(client, job["id"])
        assert completed["status"] == "completed", completed

        structure = client.get(f"/v1/documents/{document_id}/structure").json()
        blocks = structure["pages"][0]["blocks"]
        tables = [block for block in blocks if block["type"] == "table"]
        assert len(tables) == 1, blocks
        assert tables[0]["source"] == "digital_pdf_table"
        assert tables[0]["table_data"]["rows"] == [
            ["Item", "Amount"],
            ["Paper", "125"],
            ["Service", "250"],
        ]

def test_rejects_file_with_pdf_extension_but_invalid_content(tmp_path: Path) -> None:
    client = TestClient(create_app(tmp_path / "server-data"))
    response = client.post(
        "/documents",
        files={"file": ("fake.pdf", b"not a PDF", "application/pdf")},
    )
    assert response.status_code == 415


def test_png_upload_and_enhanced_page_attachment_are_validated_and_persisted(tmp_path: Path) -> None:
    original_pdf = tmp_path / "one-page.pdf"
    make_digital_pdf(original_pdf, "Enhanced page image attachment test.")
    image_buffer = BytesIO()
    Image.new("RGB", (320, 180), "white").save(image_buffer, format="PNG")
    png_bytes = image_buffer.getvalue()

    app = create_app(tmp_path / "server-data")
    client = TestClient(app)
    with original_pdf.open("rb") as pdf_file:
        uploaded = client.post(
            "/v1/documents",
            files=[
                ("file", ("one-page.pdf", pdf_file, "application/pdf")),
                ("enhanced_pages", ("page_0.png", png_bytes, "image/png")),
            ],
        )
    assert uploaded.status_code == 201, uploaded.text
    page_images = app.state.store.get_enhanced_page_images(uploaded.json()["id"])
    assert 0 in page_images
    with Image.open(page_images[0]) as enhanced:
        assert enhanced.size == (320, 180)

    # Standalone PNG uploads use the same magic-byte validation path.
    standalone = client.post(
        "/v1/documents",
        files={"file": ("scan.png", png_bytes, "image/png")},
    )
    assert standalone.status_code == 201, standalone.text
    assert standalone.json()["page_count"] == 1


def test_structure_requires_completed_analysis(tmp_path: Path) -> None:
    source = tmp_path / "sample.pdf"
    make_digital_pdf(source, "A short but real test paragraph.")
    client = TestClient(create_app(tmp_path / "server-data"))
    with source.open("rb") as pdf:
        document = client.post("/documents", files={"file": ("sample.pdf", pdf)}).json()

    response = client.get(f"/documents/{document['id']}/structure")
    assert response.status_code == 409


def test_versioned_contract_and_cancelled_job(tmp_path: Path) -> None:
    source = tmp_path / "versioned.pdf"
    make_digital_pdf(source, "Versioned API contract verification.")
    app = create_app(tmp_path / "server-data")

    with TestClient(app) as client:
        ready = client.get("/ready").json()
        assert ready["status"] == "ready"
        assert ready["database"] == "ok"
        assert "ocr_engine" in ready
        assert "ready_for_scanned_ocr" in ready

        with source.open("rb") as pdf:
            response = client.post(
                "/v1/documents", files={"file": ("versioned.pdf", pdf, "application/pdf")}
            )
        assert response.status_code == 201, response.text
        document = response.json()
        analyzed = client.post(f"/v1/documents/{document['id']}/analysis-jobs")
        assert analyzed.status_code == 202, analyzed.text
        job_id = analyzed.json()["id"]
        job = wait_for_job(client, job_id)
        assert job["status"] == "completed"
        structure = client.get(f"/v1/documents/{document['id']}/structure")
        assert structure.status_code == 200
        assert structure.json()["schema_version"] == "1.0"

        # A second job can be cancelled before the worker claims it.
        job_id = app.state.store.create_job(document["id"])
        cancelled = client.post(f"/v1/jobs/{job_id}/cancel")
        assert cancelled.status_code == 202, cancelled.text
        assert cancelled.json()["status"] == "cancelled"
        assert client.post(f"/v1/jobs/{job_id}/cancel").status_code == 409


def test_delete_document_removes_record_and_stored_file(tmp_path: Path) -> None:
    source = tmp_path / "sample.pdf"
    make_digital_pdf(source, "A short but real test paragraph.")
    client = TestClient(create_app(tmp_path / "server-data"))
    with source.open("rb") as pdf:
        document = client.post("/documents", files={"file": ("sample.pdf", pdf)}).json()
    document_id = document["id"]

    stored_files = list((tmp_path / "server-data" / "documents").glob(f"{document_id}.*"))
    assert len(stored_files) == 1

    deleted = client.delete(f"/documents/{document_id}")
    assert deleted.status_code == 204
    assert not stored_files[0].exists()

    missing = client.get(f"/documents/{document_id}")
    assert missing.status_code == 404

    deleted_again = client.delete(f"/documents/{document_id}")
    assert deleted_again.status_code == 404


def test_delete_document_rejects_active_job_then_cascades_checkpoints(tmp_path: Path) -> None:
    source = tmp_path / "active.pdf"
    make_digital_pdf(source, "Active job deletion safety test.")
    app = create_app(tmp_path / "server-data")
    client = TestClient(app)

    with source.open("rb") as pdf:
        document = client.post(
            "/v1/documents", files={"file": ("active.pdf", pdf, "application/pdf")}
        ).json()

    job_id = app.state.store.create_job(document["id"])
    assert len(app.state.store.get_page_results(job_id)) == 1

    blocked = client.delete(f"/v1/documents/{document['id']}")
    assert blocked.status_code == 409, blocked.text
    assert app.state.store.get_document(document["id"]) is not None

    assert app.state.store.cancel_job(job_id)
    deleted = client.delete(f"/v1/documents/{document['id']}")
    assert deleted.status_code == 204, deleted.text
    assert app.state.store.get_document(document["id"]) is None
    assert app.state.store.get_page_results(job_id) == {}


def test_api_token_protects_document_routes(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setenv("PAPER_API_TOKEN", "test-secret")
    client = TestClient(create_app(tmp_path / "server-data"))

    assert client.get("/health").status_code == 200
    assert client.get("/documents/missing").status_code == 401
    assert client.get(
        "/documents/missing", headers={"Authorization": "Bearer test-secret"}
    ).status_code == 404
    assert client.get(
        "/v1/session", headers={"Authorization": "Bearer test-secret"}
    ).json() == {"authenticated": True}
    assert client.get("/v1/session").status_code == 401


def test_require_auth_fails_closed_when_secret_is_missing(
    monkeypatch: pytest.MonkeyPatch,
    tmp_path: Path,
) -> None:
    monkeypatch.delenv("PAPER_API_TOKEN", raising=False)
    monkeypatch.delenv("PAPER_REQUIRE_AUTH", raising=False)
    client = TestClient(create_app(tmp_path / "server-data"))

    assert client.get("/health").status_code == 200
    protected = client.get("/v1/documents/missing")
    assert protected.status_code == 500
    assert "PAPER_API_TOKEN" in protected.json()["detail"]


def test_worker_recovery_reuses_completed_page_checkpoint(tmp_path: Path) -> None:
    source = tmp_path / "restart.pdf"
    page_width, page_height = A4
    pdf = canvas.Canvas(str(source), pagesize=A4)
    pdf.setFont("Helvetica", 14)
    pdf.drawString(72, page_height - 100, "First page saved checkpoint.")
    pdf.showPage()
    pdf.setFont("Helvetica", 14)
    pdf.drawString(72, page_height - 100, "Second page must be processed after restart.")
    pdf.save()

    app = create_app(tmp_path / "server-data")
    client = TestClient(app)
    with source.open("rb") as pdf_file:
        document = client.post(
            "/v1/documents", files={"file": ("restart.pdf", pdf_file)}
        ).json()

    store = app.state.store
    job_id = store.create_job(document["id"], ["eng"])
    saved_page = {
        "id": "saved-page-before-restart",
        "page_index": 0,
        "width": 595.0,
        "height": 842.0,
        "source": "digital_pdf_text",
        "blocks": [{
            "id": "saved-block",
            "page_index": 0,
            "type": "paragraph",
            "text": "First page saved checkpoint.",
            "original_text": "First page saved checkpoint.",
            "language": "en",
            "direction": "ltr",
            "confidence": 1.0,
            "reading_order": 0,
            "bbox": [0.1, 0.1, 0.8, 0.2],
            "source": "digital_pdf_text",
        }],
        "error": None,
    }
    store.save_page_result(job_id, 0, status="completed", result=saved_page)
    store.update_job(job_id, status="running", progress=0.5, stage="page:1/2")

    recovered = store.recover_interrupted_jobs()
    assert [item["id"] for item in recovered] == [job_id]
    assert recovered[0]["status"] == "queued"

    analyze_document(store, document["id"], job_id, ["eng"])

    completed = store.get_job(job_id)
    assert completed["status"] == "completed"
    result_pages = completed["result"]["pages"]
    assert result_pages[0]["id"] == "saved-page-before-restart"
    assert result_pages[0]["blocks"][0]["text"] == "First page saved checkpoint."
    assert any(
        block["text"] == "Second page must be processed after restart."
        for block in result_pages[1]["blocks"]
    )


def test_page_checkpoint_is_persisted_for_completed_job(tmp_path: Path) -> None:
    source = tmp_path / "checkpoint.pdf"
    make_digital_pdf(source, "Checkpoint persistence verification.")
    app = create_app(tmp_path / "server-data")

    with TestClient(app) as client:
        with source.open("rb") as pdf:
            document = client.post(
                "/v1/documents", files={"file": ("checkpoint.pdf", pdf)}
            ).json()

        job = client.post(f"/v1/documents/{document['id']}/analysis-jobs").json()
        completed = wait_for_job(client, job["id"])
        assert completed["status"] == "completed"
        pages = app.state.store.get_page_results(job["id"])
        assert pages[0]["status"] == "completed"
        assert pages[0]["result"]["page_index"] == 0


def test_tesseract_ocr_returns_text_confidence_and_normalized_coordinates() -> None:
    image = Image.new("RGB", (1600, 300), "white")
    draw = ImageDraw.Draw(image)
    font_path = Path(__file__).parents[2] / "app/src/main/res/font/plus_jakarta_sans.ttf"
    font = ImageFont.truetype(str(font_path), 68)
    draw.text((70, 90), "Document OCR verification 2026", fill="black", font=font)

    blocks = ocr_image(image, 0, ["eng"])
    extracted = " ".join(block["text"] for block in blocks)
    assert "Document OCR verification 2026" in extracted
    assert blocks[0]["source"] == "tesseract_ocr"
    assert 0 < blocks[0]["confidence"] <= 1
    assert len(blocks[0]["bbox"]) == 4
    assert all(0 <= coordinate <= 1 for coordinate in blocks[0]["bbox"])


def test_arabic_tesseract_ocr_returns_rtl_blocks_and_confidence() -> None:
    import pytesseract

    if "ara" not in pytesseract.get_languages(config=""):
        pytest.skip("Arabic Tesseract trained data is not installed.")

    image = Image.new("RGB", (2400, 520), (245, 245, 245))
    draw = ImageDraw.Draw(image)
    font_path = Path(__file__).parents[2] / "app/src/main/res/font/ibm_plex_sans_arabic.ttf"
    font = ImageFont.truetype(str(font_path), 92)
    draw.text(
        (2260, 150),
        "هذا اختبار للتعرف على النص العربي والأرقام ١٢٣٤٥",
        fill=(35, 35, 35),
        font=font,
        anchor="ra",
        direction="rtl",
        language="ar",
    )

    blocks = ocr_image(image, 0, ["ara"])
    assert blocks, "Arabic OCR returned no text blocks."
    extracted = " ".join(block["text"] for block in blocks)
    assert any(0x0600 <= ord(char) <= 0x06FF for char in extracted), extracted
    assert all(block["direction"] == "rtl" for block in blocks)
    assert all(0 < block["confidence"] <= 1 for block in blocks)


def test_two_hundred_page_pdf_uses_paged_results_and_persists_each_page(tmp_path: Path) -> None:
    source = tmp_path / "long-200-pages.pdf"
    page_count = 200
    pdf = canvas.Canvas(str(source), pagesize=A4)
    pdf.setFont("Helvetica", 11)
    for index in range(page_count):
        pdf.drawString(60, A4[1] - 80, f"Long document page {index + 1:03d} checkpoint verification.")
        pdf.showPage()
    pdf.save()

    app = create_app(tmp_path / "server-data")
    client = TestClient(app)
    with source.open("rb") as pdf_file:
        uploaded = client.post(
            "/v1/documents",
            files={"file": ("long-200-pages.pdf", pdf_file, "application/pdf")},
        )
    assert uploaded.status_code == 201, uploaded.text
    document = uploaded.json()
    assert document["page_count"] == page_count

    job_id = app.state.store.create_job(document["id"], ["eng"])
    analyze_document(app.state.store, document["id"], job_id, ["eng"])

    completed = app.state.store.get_job(job_id)
    assert completed["status"] == "completed", completed
    assert completed["result"]["page_count"] == page_count
    assert completed["result"]["pages_paged"] is True
    assert completed["result"]["pages"] == []

    manifest = client.get(f"/v1/documents/{document['id']}/structure/manifest")
    assert manifest.status_code == 200, manifest.text
    assert manifest.json()["page_count"] == page_count
    assert manifest.json()["pages"] == []

    last_page = client.get(f"/v1/documents/{document['id']}/pages/199")
    assert last_page.status_code == 200, last_page.text
    assert last_page.json()["page_index"] == 199
    assert any("page 200" in block["text"].lower() for block in last_page.json()["blocks"])

    # Legacy full-structure endpoint remains backwards compatible.
    full = client.get(f"/v1/documents/{document['id']}/structure")
    assert full.status_code == 200, full.text
    assert len(full.json()["pages"]) == page_count


def test_arabic_extended_ranges_and_rtl_table_classification() -> None:
    from app.main import contains_arabic

    assert contains_arabic("تقرير مالي")
    assert contains_arabic("\uFE91")  # Arabic presentation form
    assert contains_arabic("\u0750")  # Arabic supplement
    assert not contains_arabic("Financial Report 2026")
    assert detect_language("\uFE91\uFEE3", ["eng", "ara"]) == "ar"


def test_job_pause_resume_and_retry_preserve_page_checkpoints(tmp_path: Path) -> None:
    source = tmp_path / "pause-resume.pdf"
    pdf = canvas.Canvas(str(source), pagesize=A4)
    pdf.setFont("Helvetica", 12)
    pdf.drawString(60, A4[1] - 80, "Page one checkpoint kept.")
    pdf.showPage()
    pdf.drawString(60, A4[1] - 80, "Page two resumed.")
    pdf.save()

    app = create_app(tmp_path / "server-data")
    client = TestClient(app)
    with source.open("rb") as pdf_file:
        doc = client.post(
            "/v1/documents", files={"file": ("pause-resume.pdf", pdf_file, "application/pdf")}
        ).json()

    store = app.state.store
    job_id = store.create_job(doc["id"], ["eng"])
    saved_page = {
        "id": "p0-checkpoint",
        "page_index": 0,
        "width": 595.0,
        "height": 842.0,
        "source": "digital_pdf_text",
        "blocks": [],
        "error": None,
    }
    store.save_page_result(job_id, 0, status="completed", result=saved_page)
    store.save_page_result(job_id, 1, status="failed", error="transient error")

    job_info = client.get(f"/v1/jobs/{job_id}").json()
    assert job_info["total_pages"] == 2
    assert job_info["completed_pages"] == 1
    assert job_info["failed_pages"] == 1
    assert job_info["remaining_pages"] == 0

    paused = client.post(f"/v1/jobs/{job_id}/pause")
    assert paused.status_code == 202, paused.text
    assert paused.json()["status"] == "paused"

    resumed = client.post(f"/v1/jobs/{job_id}/resume")
    assert resumed.status_code == 202, resumed.text
    assert resumed.json()["status"] == "queued"
    pages = store.get_page_results(job_id)
    assert pages[0]["status"] == "completed"
    assert pages[1]["status"] == "queued"

    retried = client.post(f"/v1/jobs/{job_id}/pause")
    assert retried.status_code == 202
    retry_res = client.post(f"/v1/jobs/{job_id}/retry?languages=eng")
    assert retry_res.status_code == 202, retry_res.text
    assert retry_res.json()["progress"] == 0.5
    assert store.get_page_result(job_id, 0)["status"] == "completed"


def test_list_documents_and_update_structure_endpoint(tmp_path: Path) -> None:
    source = tmp_path / "editable.pdf"
    make_digital_pdf(source, "Original backend text.")
    app = create_app(tmp_path / "server-data")
    with TestClient(app) as client:
        with source.open("rb") as pdf_file:
            doc = client.post(
                "/v1/documents", files={"file": ("editable.pdf", pdf_file, "application/pdf")}
            ).json()

        listed = client.get("/v1/documents")
        assert listed.status_code == 200
        assert any(item["id"] == doc["id"] for item in listed.json())

        started = client.post(f"/v1/documents/{doc['id']}/analysis-jobs?languages=eng").json()
        completed = wait_for_job(client, started["id"])
        assert completed["status"] == "completed"

        updated_pages = [{
            "id": "edited-p0",
            "page_index": 0,
            "width": 595.0,
            "height": 842.0,
            "source": "digital_pdf_text",
            "blocks": [{
                "id": "b1",
                "page_index": 0,
                "type": "paragraph",
                "text": "نص عربي معدل",
                "original_text": "Original backend text.",
                "language": "ar",
                "direction": "rtl",
                "confidence": 1.0,
                "reading_order": 0,
                "bbox": [0.1, 0.1, 0.9, 0.2],
                "source": "digital_pdf_text",
            }],
            "error": None,
        }]
        put_res = client.put(
            f"/v1/documents/{doc['id']}/structure",
            json={"schema_version": "1.0", "pages": updated_pages},
        )
        assert put_res.status_code == 200, put_res.text
        fetched = client.get(f"/v1/documents/{doc['id']}/structure").json()
        assert fetched["pages"][0]["blocks"][0]["text"] == "نص عربي معدل"

