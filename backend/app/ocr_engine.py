"""Pluggable OCR engine abstraction, PaddleOCR/PP-StructureV3 adapter, Surya fallback, and dispatcher.

Design rules:
- Zero fake/mock OCR outputs. If an engine or its model weights are missing, it reports
  unavailable honestly and raises OcrEngineUnavailableError when invoked directly.
- Heavy native dependencies (pytesseract, paddleocr, paddlepaddle, surya-ocr) are imported lazily.
- Selection among engines uses confidence & structure scoring rather than blind text merging.
"""
from __future__ import annotations

import importlib.util
import os
import shutil
import threading
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

from .document_intelligence import (
    MIN_TABLE_CONFIDENCE,
    TableNormalizer,
    clamp_bbox,
    compute_average_confidence,
    detect_direction,
    detect_language,
    normalize_arabic_text,
    table_element_or_unknown,
)
from .preprocessing import PreprocessingProfile, preprocess_page_image

DEFAULT_CONFIDENCE_THRESHOLD = float(os.getenv("PAPER_OCR_CONFIDENCE_THRESHOLD", "0.80"))


class OcrEngineUnavailableError(RuntimeError):
    """Raised when an OCR engine package, binary, or model directory is unavailable."""


@dataclass
class PageAnalysis:
    """Standardized output produced by any OcrEngine for a single page."""

    engine: str
    engine_version: str
    source: str
    elements: list[dict[str, Any]]
    confidence_avg: float
    preprocessing_profile: dict[str, Any] = field(default_factory=dict)
    rotation: int = 0
    warnings: list[str] = field(default_factory=list)


class OcrEngine(Protocol):
    name: str
    version: str

    def is_available(self) -> bool:
        ...

    def availability_details(self) -> dict[str, Any]:
        ...

    def analyze_page(
        self,
        image: Any,
        page_index: int,
        requested_languages: list[str],
    ) -> PageAnalysis:
        ...


def _module_installed(module_name: str) -> bool:
    return importlib.util.find_spec(module_name) is not None


def _detect_gpu_available() -> bool:
    try:
        if _module_installed("paddle"):
            import paddle  # type: ignore[import-not-found]

            return bool(paddle.device.is_compiled_with_cuda())
        if _module_installed("torch"):
            import torch  # type: ignore[import-not-found]

            return bool(torch.cuda.is_available())
    except Exception:
        return False
    return False


class TesseractEngine:
    """CPU baseline OCR adapter wrapping Tesseract (--oem 1 --psm 3)."""

    name = "tesseract"
    version = "tesseract-legacy-v1"

    def is_available(self) -> bool:
        return _module_installed("pytesseract") and shutil.which("tesseract") is not None

    def availability_details(self) -> dict[str, Any]:
        binary = shutil.which("tesseract")
        has_pkg = _module_installed("pytesseract")
        return {
            "name": self.name,
            "version": self.version,
            "available": bool(has_pkg and binary),
            "python_package": has_pkg,
            "binary_path": binary,
            "supports_layout": False,
            "supports_tables": False,
            "hardware": "cpu",
        }

    def analyze_page(
        self,
        image: Any,
        page_index: int,
        requested_languages: list[str],
    ) -> PageAnalysis:
        if not self.is_available():
            raise OcrEngineUnavailableError(
                "Tesseract OCR is not installed; install tesseract-ocr with ara/fra/eng data or use the Docker image."
            )
        import pytesseract  # Lazy import

        languages = "+".join(requested_languages) if requested_languages else "ara"
        normalized_image, profile = preprocess_page_image(image, for_tesseract=True)
        try:
            data = pytesseract.image_to_data(
                normalized_image,
                lang=languages,
                config="--oem 1 --psm 3",
                output_type=pytesseract.Output.DICT,
            )
        except pytesseract.TesseractNotFoundError as exc:
            raise OcrEngineUnavailableError(
                "Tesseract OCR executable not found."
            ) from exc
        except pytesseract.TesseractError as exc:
            raise RuntimeError(
                f"Tesseract could not run for language set '{languages}': {exc}"
            ) from exc

        width, height = image.size
        width = max(int(width), 1)
        height = max(int(height), 1)

        lines: dict[tuple[int, int, int], list[tuple[str, float, int, int, int, int]]] = {}
        for i, raw_word in enumerate(data.get("text", [])):
            word = str(raw_word or "").strip()
            try:
                confidence = float(data["conf"][i])
            except (ValueError, TypeError, KeyError):
                continue
            if not word or confidence < 0:
                continue
            key = (int(data["block_num"][i]), int(data["par_num"][i]), int(data["line_num"][i]))
            lines.setdefault(key, []).append(
                (
                    word,
                    confidence,
                    int(data["left"][i]),
                    int(data["top"][i]),
                    int(data["width"][i]),
                    int(data["height"][i]),
                )
            )

        elements: list[dict[str, Any]] = []
        for words in lines.values():
            text = normalize_arabic_text(" ".join(item[0] for item in words))
            if not text:
                continue
            x0 = min(item[2] for item in words)
            y0 = min(item[3] for item in words)
            x1 = max(item[2] + item[4] for item in words)
            y1 = max(item[3] + item[5] for item in words)
            conf = round(sum(item[1] for item in words) / len(words) / 100.0, 4)
            elements.append(
                {
                    "id": str(uuid.uuid4()),
                    "page_index": page_index,
                    "type": "paragraph",
                    "text": text,
                    "original_text": text,
                    "language": detect_language(text, requested_languages),
                    "direction": detect_direction(text),
                    "confidence": conf,
                    "reading_order": len(elements),
                    "bbox": clamp_bbox([x0 / width, y0 / height, x1 / width, y1 / height]),
                    "source": "tesseract_ocr",
                    "engine_version": self.version,
                }
            )

        return PageAnalysis(
            engine=self.name,
            engine_version=self.version,
            source="tesseract_ocr",
            elements=elements,
            confidence_avg=compute_average_confidence(elements),
            preprocessing_profile=profile.to_dict(),
        )


class PaddleOcrEngine:
    """Adapter for PaddleOCR 3.x / PP-StructureV3 (primary self-hosted layout + table + Arabic OCR engine).

    Models must be stored in a persistent volume (PAPER_MODEL_DIR) to avoid runtime downloads.
    If PaddleOCR or PaddlePaddle is not installed, this adapter reports unavailable honestly.
    """

    name = "paddleocr"

    def __init__(self, model_dir: str | Path | None = None, lang: str = "ar") -> None:
        self.model_dir = Path(model_dir or os.getenv("PAPER_MODEL_DIR", "/var/lib/paper/models"))
        self.lang = lang
        self._pipeline: Any | None = None
        self._lock = threading.Lock()

    @property
    def version(self) -> str:
        try:
            import paddleocr  # type: ignore[import-not-found]

            return f"paddleocr-{getattr(paddleocr, '__version__', '3.x')}"
        except ImportError:
            return "paddleocr-not-installed"

    def inspect_model_dir(self) -> dict[str, Any]:
        """Inspect local persistent model storage without downloading anything."""
        exists = self.model_dir.exists() and self.model_dir.is_dir()
        file_count = 0
        total_bytes = 0
        if exists:
            for item in self.model_dir.rglob("*"):
                if item.is_file():
                    try:
                        size = item.stat().st_size
                    except OSError:
                        continue
                    if size > 0:
                        file_count += 1
                        total_bytes += size
        offline_only = os.getenv("PAPER_OFFLINE_MODELS", "0").lower() in {"1", "true", "yes"}
        return {
            "model_dir": str(self.model_dir),
            "model_dir_present": exists,
            "model_file_count": file_count,
            "model_bytes": total_bytes,
            "models_ready": bool(exists and file_count > 0),
            "offline_only": offline_only,
        }

    def is_available(self) -> bool:
        if not (_module_installed("paddleocr") and _module_installed("paddle")):
            return False
        info = self.inspect_model_dir()
        if info["offline_only"] and not info["models_ready"]:
            return False
        return True

    def availability_details(self) -> dict[str, Any]:
        has_paddleocr = _module_installed("paddleocr")
        has_paddle = _module_installed("paddle")
        model_info = self.inspect_model_dir()
        ready = bool(
            has_paddleocr
            and has_paddle
            and (model_info["models_ready"] or not model_info["offline_only"])
        )
        return {
            "name": self.name,
            "version": self.version,
            "available": ready,
            "python_package": has_paddleocr,
            "paddle_runtime": has_paddle,
            "default_lang": self.lang,
            "supports_layout": True,
            "supports_tables": True,
            "hardware": "gpu" if _detect_gpu_available() else "cpu",
            "install_hint": "Install requirements-ocr-paddle.txt via Dockerfile.paddle on a Linux/Docker host.",
            **model_info,
        }

    def _get_pipeline(self, requested_languages: list[str]) -> Any:
        if not (_module_installed("paddleocr") and _module_installed("paddle")):
            raise OcrEngineUnavailableError(
                "PaddleOCR / PP-StructureV3 is not installed in this runtime. "
                "Deploy with backend/Dockerfile.paddle and mount PAPER_MODEL_DIR."
            )
        model_info = self.inspect_model_dir()
        if model_info["offline_only"] and not model_info["models_ready"]:
            raise OcrEngineUnavailableError(
                f"PAPER_OFFLINE_MODELS=1 is set, but no model files were found in {self.model_dir}. "
                "Pre-populate the persistent volume before starting the server."
            )
        with self._lock:
            if self._pipeline is not None:
                return self._pipeline
            import numpy as np  # noqa: F401
            from paddleocr import PPStructureV3  # type: ignore[import-not-found]

            # Map project language tags to PaddleOCR lang code (Arabic default).
            lang = "ar"
            req = {r.lower() for r in requested_languages}
            if req and "ara" not in req and "ar" not in req:
                if "fra" in req or "fr" in req:
                    lang = "fr"
                elif "eng" in req or "en" in req:
                    lang = "en"

            self.lang = lang
            try:
                self._pipeline = PPStructureV3(
                    lang=lang,
                    use_doc_orientation_classify=True,
                    use_doc_unwarping=False,
                    use_textline_orientation=True,
                )
            except Exception as exc:
                raise OcrEngineUnavailableError(
                    f"Failed to initialize PaddleOCR/PP-StructureV3 models from {self.model_dir}: {exc}"
                ) from exc
            return self._pipeline

    def analyze_page(
        self,
        image: Any,
        page_index: int,
        requested_languages: list[str],
    ) -> PageAnalysis:
        pipeline = self._get_pipeline(requested_languages)
        import numpy as np  # type: ignore[import-not-found]

        normalized_image, profile = preprocess_page_image(image, for_tesseract=False)
        width, height = normalized_image.size
        width = max(int(width), 1)
        height = max(int(height), 1)

        rgb_array = np.array(normalized_image)
        raw_results = pipeline.predict(rgb_array)
        elements = self._map_pp_structure_output(
            raw_results=raw_results,
            page_index=page_index,
            width=width,
            height=height,
            requested_languages=requested_languages,
        )
        return PageAnalysis(
            engine=self.name,
            engine_version=self.version,
            source="paddleocr_pp_structure_v3",
            elements=elements,
            confidence_avg=compute_average_confidence(elements),
            preprocessing_profile=profile.to_dict(),
        )

    def _map_pp_structure_output(
        self,
        *,
        raw_results: Any,
        page_index: int,
        width: int,
        height: int,
        requested_languages: list[str],
    ) -> list[dict[str, Any]]:
        elements: list[dict[str, Any]] = []
        items = raw_results if isinstance(raw_results, list) else [raw_results]
        for res in items:
            payload = getattr(res, "json", None)
            if isinstance(payload, dict):
                data = payload.get("res", payload)
            elif isinstance(res, dict):
                data = res.get("res", res)
            else:
                continue

            # Parse layout regions & tables emitted by PP-StructureV3.
            parsing_list = data.get("parsing_res_list") or []
            table_list = data.get("table_res_list") or []

            for tbl in table_list:
                bbox_px = tbl.get("bbox") or tbl.get("block_bbox") or [0, 0, width, height]
                norm_bbox = clamp_bbox(
                    [
                        float(bbox_px[0]) / width,
                        float(bbox_px[1]) / height,
                        float(bbox_px[2]) / width,
                        float(bbox_px[3]) / height,
                    ]
                )
                pred_html = str(tbl.get("pred_html") or "")
                conf = float(tbl.get("score") or 0.85)
                normalized_table = TableNormalizer.from_html(pred_html, confidence=conf)
                elements.append(
                    table_element_or_unknown(
                        normalized_table,
                        page_index=page_index,
                        bbox=norm_bbox,
                        requested=requested_languages,
                        source="paddleocr_pp_structure_v3_table",
                        engine_version=self.version,
                        confidence=conf,
                        min_table_confidence=MIN_TABLE_CONFIDENCE,
                    )
                )

            for block in parsing_list:
                label = str(block.get("block_label") or "text").lower()
                if label == "table" and table_list:
                    continue  # Avoid duplicating table regions already mapped above.
                bbox_px = block.get("block_bbox") or [0, 0, width, height]
                norm_bbox = clamp_bbox(
                    [
                        float(bbox_px[0]) / width,
                        float(bbox_px[1]) / height,
                        float(bbox_px[2]) / width,
                        float(bbox_px[3]) / height,
                    ]
                )
                raw_text = normalize_arabic_text(str(block.get("block_content") or ""))
                if not raw_text and label not in {"figure", "image"}:
                    continue
                mapped_type = _map_layout_label(label)
                conf = float(block.get("block_score") or 0.85)
                elements.append(
                    {
                        "id": str(uuid.uuid4()),
                        "page_index": page_index,
                        "type": mapped_type,
                        "text": raw_text,
                        "original_text": raw_text,
                        "language": detect_language(raw_text, requested_languages),
                        "direction": detect_direction(raw_text) if raw_text else "rtl",
                        "confidence": round(max(0.0, min(1.0, conf)), 4),
                        "reading_order": len(elements),
                        "bbox": norm_bbox,
                        "source": "paddleocr_pp_structure_v3",
                        "engine_version": self.version,
                    }
                )
        return elements


def _map_layout_label(label: str) -> str:
    if label in {"doc_title", "title", "heading"}:
        return "heading_1"
    if label in {"paragraph_title", "section_title", "sub_title"}:
        return "heading_2"
    if label in {"header", "running_header"}:
        return "header"
    if label in {"footer", "page_number", "number"}:
        return "footer"
    if label in {"footnote", "reference"}:
        return "footnote"
    if label in {"figure", "image", "chart"}:
        return "image"
    if label in {"table"}:
        return "unknown_region"
    return "paragraph"


class SuryaFallbackEngine:
    """Optional fallback OCR adapter for Surya.

    NOTE: Verify Surya code license (Apache-2.0) vs. individual model-weight license
    terms before commercial redistribution (see backend/LICENSES.md).
    """

    name = "surya"
    version = "surya-adapter-v1"

    def is_available(self) -> bool:
        return _module_installed("surya") and _module_installed("torch")

    def availability_details(self) -> dict[str, Any]:
        has_surya = _module_installed("surya")
        has_torch = _module_installed("torch")
        return {
            "name": self.name,
            "version": self.version,
            "available": bool(has_surya and has_torch),
            "python_package": has_surya,
            "torch_runtime": has_torch,
            "supports_layout": True,
            "supports_tables": False,
            "hardware": "gpu" if _detect_gpu_available() else "cpu",
            "license_note": "Verify Surya model weight license separately from Apache-2.0 code.",
        }

    def analyze_page(
        self,
        image: Any,
        page_index: int,
        requested_languages: list[str],
    ) -> PageAnalysis:
        if not self.is_available():
            raise OcrEngineUnavailableError(
                "Surya fallback engine is not installed in this runtime."
            )
        from surya.ocr import run_ocr  # type: ignore[import-not-found]
        from surya.model.detection.model import load_model as load_det_model  # type: ignore[import-not-found]
        from surya.model.detection.model import load_processor as load_det_processor  # type: ignore[import-not-found]
        from surya.model.recognition.model import load_model as load_rec_model  # type: ignore[import-not-found]
        from surya.model.recognition.processor import load_processor as load_rec_processor  # type: ignore[import-not-found]

        normalized_image, profile = preprocess_page_image(image, for_tesseract=False)
        width, height = normalized_image.size
        width = max(int(width), 1)
        height = max(int(height), 1)

        langs = []
        for code in requested_languages:
            c = code.lower()
            if c in {"ara", "ar"}:
                langs.append("ar")
            elif c in {"fra", "fr"}:
                langs.append("fr")
            elif c in {"eng", "en"}:
                langs.append("en")
        langs = langs or ["ar"]

        det_processor, det_model = load_det_processor(), load_det_model()
        rec_model, rec_processor = load_rec_model(), load_rec_processor()
        predictions = run_ocr(
            [normalized_image],
            [langs],
            det_model,
            det_processor,
            rec_model,
            rec_processor,
        )
        elements: list[dict[str, Any]] = []
        if predictions:
            for line in getattr(predictions[0], "text_lines", []):
                text = normalize_arabic_text(str(getattr(line, "text", "") or ""))
                if not text:
                    continue
                bbox_px = getattr(line, "bbox", [0, 0, width, height])
                conf = float(getattr(line, "confidence", 0.8) or 0.8)
                elements.append(
                    {
                        "id": str(uuid.uuid4()),
                        "page_index": page_index,
                        "type": "paragraph",
                        "text": text,
                        "original_text": text,
                        "language": detect_language(text, requested_languages),
                        "direction": detect_direction(text),
                        "confidence": round(max(0.0, min(1.0, conf)), 4),
                        "reading_order": len(elements),
                        "bbox": clamp_bbox(
                            [
                                float(bbox_px[0]) / width,
                                float(bbox_px[1]) / height,
                                float(bbox_px[2]) / width,
                                float(bbox_px[3]) / height,
                            ]
                        ),
                        "source": "surya_ocr",
                        "engine_version": self.version,
                    }
                )
        return PageAnalysis(
            engine=self.name,
            engine_version=self.version,
            source="surya_ocr",
            elements=elements,
            confidence_avg=compute_average_confidence(elements),
            preprocessing_profile=profile.to_dict(),
        )


def _score_analysis(analysis: PageAnalysis) -> tuple[int, float, int]:
    """Rank competing engine outputs without blindly merging incompatible text."""
    has_text = 1 if any(str(el.get("text") or "").strip() or el.get("type") == "table" for el in analysis.elements) else 0
    unknown_penalty = -sum(1 for el in analysis.elements if el.get("type") == "unknown_region")
    return (has_text, round(analysis.confidence_avg, 4), unknown_penalty)


class OcrDispatcher:
    """Routes scanned pages to the configured primary engine with confidence-gated fallback."""

    def __init__(
        self,
        *,
        preferred_engine: str | None = None,
        fallback_engine: str | None = None,
        confidence_threshold: float | None = None,
        engines: dict[str, OcrEngine] | None = None,
    ) -> None:
        self.preferred_engine = (preferred_engine or os.getenv("PAPER_OCR_ENGINE", "auto")).strip().lower()
        self.fallback_engine = (fallback_engine or os.getenv("PAPER_FALLBACK_ENGINE", "none")).strip().lower()
        self.confidence_threshold = (
            DEFAULT_CONFIDENCE_THRESHOLD
            if confidence_threshold is None
            else max(0.0, min(1.0, float(confidence_threshold)))
        )
        self.engines: dict[str, OcrEngine] = engines or {
            "paddleocr": PaddleOcrEngine(),
            "tesseract": TesseractEngine(),
            "surya": SuryaFallbackEngine(),
        }

    def select_primary(self) -> OcrEngine | None:
        pref = self.preferred_engine
        if pref in {"paddle", "paddleocr"}:
            eng = self.engines.get("paddleocr")
            return eng if eng and eng.is_available() else None
        if pref == "tesseract":
            eng = self.engines.get("tesseract")
            return eng if eng and eng.is_available() else None
        # auto: prefer PaddleOCR/PP-StructureV3 when installed, then Tesseract.
        for key in ("paddleocr", "tesseract"):
            eng = self.engines.get(key)
            if eng and eng.is_available():
                return eng
        return None

    def select_fallback(self, primary_name: str) -> OcrEngine | None:
        fb = self.fallback_engine
        if fb in {"", "none", "off"}:
            return None
        key = "paddleocr" if fb == "paddle" else fb
        if key == primary_name:
            return None
        eng = self.engines.get(key)
        return eng if eng and eng.is_available() else None

    def status_report(self) -> dict[str, Any]:
        primary = self.select_primary()
        fallback = self.select_fallback(primary.name) if primary else None
        engine_details = {name: engine.availability_details() for name, engine in self.engines.items()}
        return {
            "configured_primary": self.preferred_engine,
            "configured_fallback": self.fallback_engine,
            "confidence_threshold": self.confidence_threshold,
            "active_primary": primary.name if primary else None,
            "active_fallback": fallback.name if fallback else None,
            "ready_for_scanned_ocr": primary is not None,
            "gpu_available": _detect_gpu_available(),
            "model_dir": os.getenv("PAPER_MODEL_DIR", "/var/lib/paper/models"),
            "offline_models_only": os.getenv("PAPER_OFFLINE_MODELS", "0").lower() in {"1", "true", "yes"},
            "engines": engine_details,
        }

    def analyze_page(
        self,
        image: Any,
        page_index: int,
        requested_languages: list[str],
    ) -> PageAnalysis:
        primary = self.select_primary()
        if primary is None:
            raise OcrEngineUnavailableError(
                f"No OCR engine is available (configured='{self.preferred_engine}'). "
                "Deploy with PaddleOCR (Dockerfile.paddle) or Tesseract (Dockerfile)."
            )

        primary_result = primary.analyze_page(image, page_index, requested_languages)
        needs_fallback = (
            primary_result.confidence_avg < self.confidence_threshold
            or not primary_result.elements
            or any(el.get("type") == "unknown_region" for el in primary_result.elements)
        )
        if not needs_fallback:
            return primary_result

        fallback = self.select_fallback(primary.name)
        if fallback is None:
            return primary_result

        try:
            fallback_result = fallback.analyze_page(image, page_index, requested_languages)
        except Exception as exc:
            primary_result.warnings.append(f"fallback_engine_failed:{fallback.name}:{exc}")
            return primary_result

        if _score_analysis(fallback_result) > _score_analysis(primary_result):
            fallback_result.warnings.append(
                f"selected_fallback_over_{primary.name}({primary_result.confidence_avg:.2f}->{fallback_result.confidence_avg:.2f})"
            )
            return fallback_result

        primary_result.warnings.append(
            f"retained_primary_over_{fallback.name}({primary_result.confidence_avg:.2f}>={fallback_result.confidence_avg:.2f})"
        )
        return primary_result
