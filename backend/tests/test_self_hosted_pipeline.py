"""Stdlib unittest suite for Paper's pure-Python self-hosted OCR modules.

Runs without Docker, GPU, FastAPI, PaddleOCR, or Tesseract installed.
Validates document intelligence, Arabic/BiDi handling, table normalization,
Schema v2/v1 compatibility, OCR dispatcher fallback logic, reconstruction
security (XSS escaping), and 100/200-page checkpoint simulation.
"""
from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.document_intelligence import (
    SCHEMA_VERSION_V2,
    TableNormalizer,
    build_schema_v2_page,
    contains_arabic,
    detect_direction,
    detect_language,
    normalize_arabic_text,
    sort_elements_reading_order,
    strip_page_to_schema_v1,
    table_element_or_unknown,
    upgrade_page_to_schema_v2,
)
from app.ocr_engine import (
    OcrDispatcher,
    OcrEngineUnavailableError,
    PaddleOcrEngine,
    PageAnalysis,
    SuryaFallbackEngine,
)
from app.preprocessing import compute_render_scale
from app.reconstruction import reconstruct_html, reconstruct_json, reconstruct_markdown


class _FakeTestEngine:
    """Test double used strictly inside unit tests to verify dispatcher gating logic."""

    def __init__(self, name: str, confidence: float, elements: list[dict], available: bool = True) -> None:
        self.name = name
        self.version = f"{name}-test"
        self._confidence = confidence
        self._elements = elements
        self._available = available
        self.calls = 0

    def is_available(self) -> bool:
        return self._available

    def availability_details(self) -> dict:
        return {"name": self.name, "available": self._available, "version": self.version}

    def analyze_page(self, image, page_index: int, requested_languages: list[str]) -> PageAnalysis:
        self.calls += 1
        return PageAnalysis(
            engine=self.name,
            engine_version=self.version,
            source=f"{self.name}_test",
            elements=self._elements,
            confidence_avg=self._confidence,
        )


class DocumentIntelligenceTests(unittest.TestCase):
    def test_arabic_detection_and_diacritics_preservation(self) -> None:
        sample = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ"
        normalized = normalize_arabic_text(sample)
        self.assertTrue(contains_arabic(normalized))
        self.assertEqual(detect_language(normalized, ["ara"]), "ar")
        self.assertEqual(detect_direction(normalized), "rtl")
        self.assertIn("\u0650", normalized)  # kasra preserved
        self.assertIn("\u064E", normalized)  # fatha preserved

    def test_mixed_bidi_first_strong_character(self) -> None:
        self.assertEqual(detect_direction("Invoice رقم 2026"), "ltr")
        self.assertEqual(detect_direction("فاتورة رقم INV-2026"), "rtl")
        self.assertEqual(detect_language("Résumé financier", ["fra", "eng"]), "fr")

    def test_html_table_normalization_preserves_spans_and_rtl(self) -> None:
        html_tbl = """
        <table>
          <thead>
            <tr><th colspan="2">بيانات الفاتورة</th><th>المبلغ</th></tr>
          </thead>
          <tbody>
            <tr><td rowspan="2">البند</td><td>خدمة الاستضافة</td><td>1500</td></tr>
            <tr><td>الدعم الفني</td><td>500</td></tr>
          </tbody>
        </table>
        """
        table = TableNormalizer.from_html(html_tbl, confidence=0.91)
        self.assertIsNotNone(table)
        assert table is not None
        self.assertTrue(table.is_rtl)
        self.assertEqual(table.row_count, 3)
        self.assertEqual(table.column_count, 3)
        self.assertIn("table_has_merged_cells", table.warnings)
        header_cell = table.cells[0]
        self.assertEqual(header_cell.column_span, 2)
        self.assertTrue(header_cell.is_header)
        rowspan_cell = next(c for c in table.cells if c.text == "البند")
        self.assertEqual(rowspan_cell.row_span, 2)

    def test_low_confidence_table_degrades_to_unknown_region(self) -> None:
        table = TableNormalizer.from_rows([["أ", "ب"], ["1", "2"]], confidence=0.40)
        el = table_element_or_unknown(
            table,
            page_index=0,
            bbox=[0.1, 0.2, 0.9, 0.6],
            requested=["ara"],
            source="paddleocr_pp_structure_v3_table",
            engine_version="3.0",
            fallback_text="أ ب 1 2",
        )
        self.assertEqual(el["type"], "unknown_region")
        self.assertIn("low_confidence_table_preserved_as_unknown_region", el["warnings"])
        v1_page = strip_page_to_schema_v1(
            build_schema_v2_page(
                page_index=0,
                width=595,
                height=842,
                elements=[el],
                source="paddleocr_pp_structure_v3",
                engine="paddleocr",
                engine_version="3.0",
            )
        )
        self.assertEqual(v1_page["blocks"][0]["type"], "paragraph")
        self.assertIn("منطقة غير مؤكدة", v1_page["blocks"][0]["text"])

    def test_multicolumn_rtl_reading_order(self) -> None:
        elements = [
            {"id": "left", "bbox": [0.05, 0.20, 0.45, 0.40], "direction": "rtl", "text": "العمود الأيسر"},
            {"id": "right", "bbox": [0.55, 0.20, 0.95, 0.40], "direction": "rtl", "text": "العمود الأيمن"},
            {"id": "title", "bbox": [0.05, 0.05, 0.95, 0.12], "direction": "rtl", "text": "عنوان رئيسي"},
            {"id": "footer", "bbox": [0.05, 0.85, 0.95, 0.95], "direction": "rtl", "text": "تذييل"},
        ]
        ordered = sort_elements_reading_order(elements, page_direction="rtl")
        self.assertEqual([e["id"] for e in ordered], ["title", "right", "left", "footer"])
        self.assertEqual([e["reading_order"] for e in ordered], [0, 1, 2, 3])

    def test_schema_v1_to_v2_upgrade_roundtrip(self) -> None:
        v1_page = {
            "id": "p0",
            "page_index": 0,
            "width": 595,
            "height": 842,
            "source": "digital_pdf_table",
            "blocks": [
                {
                    "id": "t1",
                    "page_index": 0,
                    "type": "table",
                    "text": "",
                    "original_text": "",
                    "language": "ar",
                    "direction": "rtl",
                    "confidence": 1.0,
                    "reading_order": 0,
                    "bbox": [0.1, 0.1, 0.9, 0.5],
                    "source": "digital_pdf_table",
                    "table_data": {"rows": [["الاسم", "القيمة"], ["بند", "100"]], "has_header_row": True, "is_rtl": True},
                }
            ],
        }
        v2 = upgrade_page_to_schema_v2(v1_page)
        self.assertEqual(v2["schema_version"], SCHEMA_VERSION_V2)
        self.assertEqual(v2["elements"][0]["table_v2"]["row_count"], 2)
        self.assertEqual(len(v2["elements"][0]["table_v2"]["cells"]), 4)
        back_to_v1 = strip_page_to_schema_v1(v2)
        self.assertNotIn("elements", back_to_v1)
        self.assertEqual(back_to_v1["blocks"][0]["table_data"]["rows"][0][0], "الاسم")


class PreprocessingTests(unittest.TestCase):
    def test_dpi_render_scale_clamping(self) -> None:
        # Standard A4 page (595x842 pt) at 250 DPI
        a4_scale = compute_render_scale(595, 842, target_dpi=250)
        self.assertAlmostEqual(a4_scale, 250 / 72.0, places=3)
        # Huge poster page capped to MAX_RENDER_LONG_SIDE_PX
        poster_scale = compute_render_scale(2000, 3000, target_dpi=300, max_long_side_px=3500)
        self.assertLessEqual(3000 * poster_scale, 3500.5)


class OcrDispatcherTests(unittest.TestCase):
    def test_real_engines_report_unavailable_honestly_without_faking(self) -> None:
        paddle = PaddleOcrEngine()
        surya = SuryaFallbackEngine()
        if not paddle.is_available():
            with self.assertRaises(OcrEngineUnavailableError):
                paddle.analyze_page(None, 0, ["ara"])
        if not surya.is_available():
            with self.assertRaises(OcrEngineUnavailableError):
                surya.analyze_page(None, 0, ["ara"])

    def test_dispatcher_skips_fallback_when_primary_confident(self) -> None:
        primary = _FakeTestEngine("paddleocr", 0.93, [{"type": "paragraph", "text": "نص واضح"}])
        fallback = _FakeTestEngine("surya", 0.95, [{"type": "paragraph", "text": "بديل"}])
        dispatcher = OcrDispatcher(
            preferred_engine="paddleocr",
            fallback_engine="surya",
            confidence_threshold=0.80,
            engines={"paddleocr": primary, "surya": fallback},
        )
        res = dispatcher.analyze_page(None, 0, ["ara"])
        self.assertEqual(res.engine, "paddleocr")
        self.assertEqual(primary.calls, 1)
        self.assertEqual(fallback.calls, 0)

    def test_dispatcher_selects_higher_scoring_fallback_without_merging(self) -> None:
        primary = _FakeTestEngine("paddleocr", 0.55, [{"type": "unknown_region", "text": "??"}])
        fallback = _FakeTestEngine("surya", 0.88, [{"type": "paragraph", "text": "نص بديل أدق"}])
        dispatcher = OcrDispatcher(
            preferred_engine="paddleocr",
            fallback_engine="surya",
            confidence_threshold=0.80,
            engines={"paddleocr": primary, "surya": fallback},
        )
        res = dispatcher.analyze_page(None, 0, ["ara"])
        self.assertEqual(res.engine, "surya")
        self.assertEqual(res.elements[0]["text"], "نص بديل أدق")
        self.assertTrue(any("selected_fallback_over_paddleocr" in w for w in res.warnings))


class ReconstructionTests(unittest.TestCase):
    def test_html_export_escapes_xss_and_preserves_spans(self) -> None:
        table = TableNormalizer.from_html(
            '<table><tr><th colspan="2">عنوان</th></tr><tr><td>أ</td><td><script>alert(1)</script>قيمة</td></tr></table>',
            confidence=0.95,
        )
        assert table is not None
        page = build_schema_v2_page(
            page_index=0,
            width=595,
            height=842,
            elements=[
                {
                    "id": "h1",
                    "type": "heading_1",
                    "text": "<b>تقرير</b> <script>alert(1)</script>",
                    "direction": "rtl",
                    "confidence": 0.99,
                    "bbox": [0.1, 0.05, 0.9, 0.12],
                    "source": "paddleocr_pp_structure_v3",
                    "engine_version": "3.0",
                },
                {
                    "id": "tbl",
                    "type": "table",
                    "direction": "rtl",
                    "confidence": 0.95,
                    "bbox": [0.1, 0.2, 0.9, 0.5],
                    "source": "paddleocr_pp_structure_v3_table",
                    "engine_version": "3.0",
                    "table_v2": table.to_v2_dict(),
                    "table_data": table.to_v1_dict(),
                },
                {
                    "id": "unk",
                    "type": "unknown_region",
                    "text": "رسم بياني",
                    "direction": "rtl",
                    "confidence": 0.4,
                    "bbox": [0.1, 0.6, 0.9, 0.8],
                    "source": "paddleocr_pp_structure_v3",
                    "engine_version": "3.0",
                    "warnings": ["low_confidence_table_preserved_as_unknown_region"],
                },
            ],
            source="paddleocr_pp_structure_v3",
            engine="paddleocr",
            engine_version="3.0",
        )
        doc_meta = {"id": "d1", "filename": "report<unsafe>.pdf", "page_count": 1}
        rendered_html = reconstruct_html(doc_meta, [page])
        self.assertIn('dir="rtl"', rendered_html)
        self.assertIn('colspan="2"', rendered_html)
        self.assertNotIn("<script>alert(1)</script>", rendered_html)
        self.assertIn("&lt;script&gt;alert(1)&lt;/script&gt;", rendered_html)
        self.assertIn("&lt;b&gt;تقرير&lt;/b&gt;", rendered_html)
        self.assertIn("unknown-region", rendered_html)

        md = reconstruct_markdown(doc_meta, [page])
        self.assertIn("# <b>تقرير</b>", md)
        self.assertIn("| عنوان |  |", md)
        self.assertIn("منطقة غير مؤكدة", md)

        raw_json = reconstruct_json(doc_meta, [page])
        parsed = json.loads(raw_json)
        self.assertEqual(parsed["schema_version"], SCHEMA_VERSION_V2)
        self.assertEqual(parsed["pages"][0]["engine"], "paddleocr")

    def test_50_100_and_200_page_checkpoint_simulation(self) -> None:
        for count in (50, 100, 200):
            checkpoints: dict[int, dict] = {}
            for idx in range(count):
                page = build_schema_v2_page(
                    page_index=idx,
                    width=595,
                    height=842,
                    elements=[
                        {
                            "id": f"p-{idx}",
                            "page_index": idx,
                            "type": "paragraph",
                            "text": f"فقرة تجريبية في الصفحة {idx + 1}",
                            "language": "ar",
                            "direction": "rtl",
                            "confidence": 0.9,
                            "bbox": [0.1, 0.1, 0.9, 0.2],
                            "source": "simulated_checkpoint",
                            "engine_version": "test-1.0",
                        }
                    ],
                    source="simulated_checkpoint",
                    engine="test",
                    engine_version="test-1.0",
                )
                checkpoints[idx] = page
            self.assertEqual(len(checkpoints), count)
            self.assertEqual(sorted(checkpoints.keys()), list(range(count)))
            self.assertEqual(checkpoints[count - 1]["elements"][0]["page_index"], count - 1)


class ModelDirAndIndependenceTests(unittest.TestCase):
    def test_paddle_model_dir_inspection(self) -> None:
        import os
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            missing_dir = Path(tmp) / "does-not-exist"
            eng_missing = PaddleOcrEngine(model_dir=missing_dir)
            info_missing = eng_missing.inspect_model_dir()
            self.assertFalse(info_missing["model_dir_present"])
            self.assertFalse(info_missing["models_ready"])
            self.assertEqual(info_missing["model_file_count"], 0)

            populated = Path(tmp) / "models"
            sub = populated / "arabic_rec"
            sub.mkdir(parents=True)
            (sub / "inference.pdmodel").write_bytes(b"weights-placeholder")
            eng_ready = PaddleOcrEngine(model_dir=populated)
            info_ready = eng_ready.inspect_model_dir()
            self.assertTrue(info_ready["model_dir_present"])
            self.assertTrue(info_ready["models_ready"])
            self.assertEqual(info_ready["model_file_count"], 1)
            self.assertGreater(info_ready["model_bytes"], 0)

            prev = os.environ.get("PAPER_OFFLINE_MODELS")
            try:
                os.environ["PAPER_OFFLINE_MODELS"] = "1"
                self.assertFalse(eng_missing.is_available())
            finally:
                if prev is None:
                    os.environ.pop("PAPER_OFFLINE_MODELS", None)
                else:
                    os.environ["PAPER_OFFLINE_MODELS"] = prev

    def test_zero_gemini_references_in_backend_app(self) -> None:
        forbidden = (
            "gemini",
            "generativelanguage",
            "google_generative_ai",
            "google.generativeai",
            "ocrprovidermode",
        )
        app_dir = BACKEND_ROOT / "app"
        violations: list[str] = []
        for py_file in sorted(app_dir.rglob("*.py")):
            text = py_file.read_text(encoding="utf-8").lower()
            for token in forbidden:
                if token in text:
                    violations.append(f"{py_file.relative_to(BACKEND_ROOT)}: {token}")
        self.assertEqual(violations, [], f"Forbidden Gemini references found: {violations}")


if __name__ == "__main__":
    unittest.main()
