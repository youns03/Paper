from pathlib import Path
import shutil

import fitz
import pytest
from PIL import Image, ImageDraw, ImageFont
from fastapi.testclient import TestClient

from app.main import create_app, detect_language, ocr_image


def make_digital_pdf(path: Path, text: str) -> None:
    pdf = fitz.open()
    page = pdf.new_page(width=595, height=842)
    page.insert_text((72, 100), text, fontsize=14)
    pdf.save(path)
    pdf.close()


def test_language_detection_avoids_guessing_ambiguous_latin_text() -> None:
    requested = ["ara", "fra", "eng"]
    assert detect_language("مرحبا بالعالم", requested) == "ar"
    assert detect_language("Bonjour, été", requested) == "fr"
    assert detect_language("Hello world", ["eng"]) == "en"
    assert detect_language("Bonjour", ["fra"]) == "fr"
    assert detect_language("Hello world", requested) == "und"


def test_upload_analyze_and_fetch_real_pdf_text(tmp_path: Path) -> None:
    source = tmp_path / "sample.pdf"
    expected = "A real digital paragraph for extraction 2026."
    make_digital_pdf(source, expected)
    client = TestClient(create_app(tmp_path / "server-data"))

    with source.open("rb") as pdf:
        response = client.post("/documents", files={"file": ("sample.pdf", pdf, "application/pdf")})
    assert response.status_code == 201, response.text
    document = response.json()
    assert document["page_count"] == 1

    started = client.post(f"/documents/{document['id']}/analyze")
    assert started.status_code == 202, started.text
    job_id = started.json()["id"]
    job = client.get(f"/jobs/{job_id}").json()
    assert job["status"] == "completed"
    assert job["progress"] == 1.0

    structure_response = client.get(f"/documents/{document['id']}/structure")
    assert structure_response.status_code == 200, structure_response.text
    structure = structure_response.json()
    blocks = structure["pages"][0]["blocks"]
    assert any(block["text"] == expected for block in blocks)
    assert all(block["source"] == "digital_pdf_text" for block in blocks)
    assert not any("placeholder" in block["text"].lower() for block in blocks)


def test_rejects_file_with_pdf_extension_but_invalid_content(tmp_path: Path) -> None:
    client = TestClient(create_app(tmp_path / "server-data"))
    response = client.post(
        "/documents",
        files={"file": ("fake.pdf", b"not a PDF", "application/pdf")},
    )
    assert response.status_code == 415


def test_structure_requires_completed_analysis(tmp_path: Path) -> None:
    source = tmp_path / "sample.pdf"
    make_digital_pdf(source, "A short but real test paragraph.")
    client = TestClient(create_app(tmp_path / "server-data"))
    with source.open("rb") as pdf:
        document = client.post("/documents", files={"file": ("sample.pdf", pdf)}).json()

    response = client.get(f"/documents/{document['id']}/structure")
    assert response.status_code == 409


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


@pytest.mark.skipif(shutil.which("tesseract") is None, reason="Tesseract executable is not installed")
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
