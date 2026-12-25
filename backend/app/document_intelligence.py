"""Pure-Python document intelligence, Arabic/BiDi helpers, table normalizer, and Schema v2 builders.

This module intentionally has zero third-party runtime dependencies so it can be
imported and thoroughly tested in lightweight environments without GPU, Docker,
PaddleOCR, or Tesseract.
"""
from __future__ import annotations

import html
import re
import unicodedata
import uuid
from dataclasses import asdict, dataclass, field
from html.parser import HTMLParser
from typing import Any

SCHEMA_VERSION_V1 = "1.0"
SCHEMA_VERSION_V2 = "2.0"

SUPPORTED_OCR_LANGUAGES = {"ara", "fra", "eng"}

MIN_TABLE_CONFIDENCE = 0.65

_FRENCH_ACCENTS = set("àâçéèêëîïôùûüÿœæÀÂÇÉÈÊËÎÏÔÙÛÜŸŒÆ")
_ARABIC_INDIC_MAP = str.maketrans("٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹", "01234567890123456789")


def contains_arabic(text: str) -> bool:
    """Return True if *text* contains any Arabic Unicode block character."""
    for char in text:
        code = ord(char)
        if (
            (0x0600 <= code <= 0x06FF)
            or (0x0750 <= code <= 0x077F)
            or (0x08A0 <= code <= 0x08FF)
            or (0xFB50 <= code <= 0xFDFF)
            or (0xFE70 <= code <= 0xFEFF)
        ):
            return True
    return False


def normalize_arabic_text(text: str) -> str:
    """Apply NFC normalization while preserving Arabic diacritics (tashkeel)."""
    return unicodedata.normalize("NFC", text).strip()


def normalize_digits_for_search(text: str) -> str:
    """Optional helper for search indexing only (never overwrites original text)."""
    return text.translate(_ARABIC_INDIC_MAP)


def detect_language(text: str, requested: list[str] | None = None) -> str:
    """Detect primary language code ('ar', 'fr', 'en', or 'und') for a text segment."""
    if contains_arabic(text):
        return "ar"
    if any(char in _FRENCH_ACCENTS for char in text):
        return "fr"
    selected = {item.lower() for item in (requested or [])}
    if selected.intersection({"fra", "fr"}) and not selected.intersection({"eng", "en"}):
        return "fr"
    if selected.intersection({"eng", "en"}) and not selected.intersection({"fra", "fr"}):
        return "en"
    return "und"


def detect_direction(text: str) -> str:
    """Determine reading direction using the first strong Unicode BiDi character."""
    for character in text:
        bidi = unicodedata.bidirectional(character)
        if bidi in {"R", "AL"}:
            return "rtl"
        if bidi == "L":
            return "ltr"
    return "ltr"


def clamp_bbox(bbox: list[float] | tuple[float, ...] | None) -> list[float]:
    """Clamp a normalized [x0, y0, x1, y1] bounding box defensively into 0..1."""
    if not bbox or len(bbox) < 4:
        return [0.0, 0.0, 1.0, 1.0]
    vals: list[float] = []
    for raw in bbox[:4]:
        try:
            f = float(raw)
        except (TypeError, ValueError):
            f = 0.0
        if f != f:  # NaN
            f = 0.0
        vals.append(max(0.0, min(1.0, round(f, 5))))
    x0, y0, x1, y1 = vals
    if x1 < x0:
        x1 = x0
    if y1 < y0:
        y1 = y0
    return [x0, y0, x1, y1]


@dataclass
class TableCell:
    """Normalized table cell supporting merged spans for Schema v2."""

    row: int
    column: int
    text: str
    row_span: int = 1
    column_span: int = 1
    is_header: bool = False
    direction: str = "ltr"
    confidence: float = 1.0
    bbox: list[float] | None = None

    def to_dict(self) -> dict[str, Any]:
        payload = asdict(self)
        if payload["bbox"] is None:
            payload.pop("bbox")
        return payload


@dataclass
class NormalizedTable:
    """Structured table representation bridging Schema v2 cells and v1 rows."""

    row_count: int
    column_count: int
    cells: list[TableCell]
    rows: list[list[str]]
    has_header_row: bool
    is_rtl: bool
    confidence: float
    warnings: list[str] = field(default_factory=list)

    def to_v2_dict(self) -> dict[str, Any]:
        return {
            "row_count": self.row_count,
            "column_count": self.column_count,
            "has_header_row": self.has_header_row,
            "is_rtl": self.is_rtl,
            "confidence": round(max(0.0, min(1.0, self.confidence)), 4),
            "cells": [cell.to_dict() for cell in self.cells],
            "rows": self.rows,
            "warnings": list(self.warnings),
        }

    def to_v1_dict(self) -> dict[str, Any]:
        return {
            "rows": self.rows,
            "has_header_row": self.has_header_row,
            "is_rtl": self.is_rtl,
        }


class _HtmlTableParser(HTMLParser):
    """Minimal pure-Python HTML table parser preserving rowspan/colspan/thead."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.raw_rows: list[list[dict[str, Any]]] = []
        self._current_row: list[dict[str, Any]] | None = None
        self._current_cell: dict[str, Any] | None = None
        self._in_thead = False
        self._table_depth = 0

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        tag_l = tag.lower()
        attr_map = {k.lower(): (v or "") for k, v in attrs}
        if tag_l == "table":
            self._table_depth += 1
        elif self._table_depth == 1:
            if tag_l == "thead":
                self._in_thead = True
            elif tag_l == "tr":
                self._current_row = []
            elif tag_l in {"td", "th"} and self._current_row is not None:
                self._current_cell = {
                    "text_parts": [],
                    "row_span": _safe_span(attr_map.get("rowspan")),
                    "column_span": _safe_span(attr_map.get("colspan")),
                    "is_header": tag_l == "th" or self._in_thead,
                }
        elif tag_l == "br" and self._current_cell is not None:
            self._current_cell["text_parts"].append("\n")

    def handle_endtag(self, tag: str) -> None:
        tag_l = tag.lower()
        if tag_l == "table" and self._table_depth > 0:
            self._table_depth -= 1
        elif self._table_depth == 1:
            if tag_l == "thead":
                self._in_thead = False
            elif tag_l in {"td", "th"} and self._current_cell is not None and self._current_row is not None:
                text = normalize_arabic_text("".join(self._current_cell["text_parts"]))
                self._current_row.append(
                    {
                        "text": text,
                        "row_span": self._current_cell["row_span"],
                        "column_span": self._current_cell["column_span"],
                        "is_header": self._current_cell["is_header"],
                    }
                )
                self._current_cell = None
            elif tag_l == "tr" and self._current_row is not None:
                if self._current_row:
                    self.raw_rows.append(self._current_row)
                self._current_row = None

    def handle_data(self, data: str) -> None:
        if self._current_cell is not None:
            self._current_cell["text_parts"].append(data)


def _safe_span(raw: str | None) -> int:
    if not raw:
        return 1
    try:
        value = int(raw.strip())
    except ValueError:
        return 1
    return max(1, min(value, 50))


class TableNormalizer:
    """Normalizes HTML tables (PP-StructureV3) and row matrices (pdfplumber)."""

    @staticmethod
    def from_rows(
        raw_rows: list[list[Any]],
        *,
        confidence: float = 1.0,
        has_header_row: bool | None = None,
        is_rtl: bool | None = None,
    ) -> NormalizedTable | None:
        cleaned_rows: list[list[str]] = []
        for row in raw_rows:
            cleaned = [normalize_arabic_text(str(cell or "")) for cell in row]
            cleaned_rows.append(cleaned)
        while cleaned_rows and not any(cell for cell in cleaned_rows[-1]):
            cleaned_rows.pop()
        if not cleaned_rows or not any(cell for row in cleaned_rows for cell in row):
            return None

        col_count = max(len(row) for row in cleaned_rows)
        padded_rows = [row + [""] * (col_count - len(row)) for row in cleaned_rows]
        all_text = " ".join(cell for row in padded_rows for cell in row if cell)
        rtl = contains_arabic(all_text) if is_rtl is None else is_rtl
        header = (len(padded_rows) > 1) if has_header_row is None else has_header_row

        cells: list[TableCell] = []
        for r_idx, row in enumerate(padded_rows):
            for c_idx, text in enumerate(row):
                cells.append(
                    TableCell(
                        row=r_idx,
                        column=c_idx,
                        text=text,
                        row_span=1,
                        column_span=1,
                        is_header=header and r_idx == 0,
                        direction=detect_direction(text) if text else ("rtl" if rtl else "ltr"),
                        confidence=confidence,
                    )
                )
        return NormalizedTable(
            row_count=len(padded_rows),
            column_count=col_count,
            cells=cells,
            rows=padded_rows,
            has_header_row=header,
            is_rtl=rtl,
            confidence=confidence,
        )

    @staticmethod
    def from_html(
        html_table: str,
        *,
        confidence: float = 0.85,
        is_rtl: bool | None = None,
    ) -> NormalizedTable | None:
        if not html_table or "<tr" not in html_table.lower():
            return None
        parser = _HtmlTableParser()
        try:
            parser.feed(html_table)
            parser.close()
        except Exception:
            return None
        if not parser.raw_rows:
            return None

        occupied: set[tuple[int, int]] = set()
        cells: list[TableCell] = []
        max_col = 0
        row_count = len(parser.raw_rows)
        warnings: list[str] = []

        for r_idx, row_items in enumerate(parser.raw_rows):
            c_idx = 0
            for item in row_items:
                while (r_idx, c_idx) in occupied:
                    c_idx += 1
                r_span = item["row_span"]
                c_span = item["column_span"]
                if r_idx + r_span > row_count:
                    row_count = r_idx + r_span
                for dr in range(r_span):
                    for dc in range(c_span):
                        occupied.add((r_idx + dr, c_idx + dc))
                max_col = max(max_col, c_idx + c_span)
                text = item["text"]
                cells.append(
                    TableCell(
                        row=r_idx,
                        column=c_idx,
                        text=text,
                        row_span=r_span,
                        column_span=c_span,
                        is_header=bool(item["is_header"]),
                        direction=detect_direction(text) if text else "ltr",
                        confidence=confidence,
                    )
                )
                c_idx += c_span

        if max_col == 0 or not cells:
            return None

        all_text = " ".join(cell.text for cell in cells if cell.text)
        rtl = contains_arabic(all_text) if is_rtl is None else is_rtl
        for cell in cells:
            if not cell.text:
                cell.direction = "rtl" if rtl else "ltr"

        # Expand merged cells into a flat v1-compatible rows matrix (empty placeholders for spanned slots).
        matrix = [["" for _ in range(max_col)] for _ in range(row_count)]
        for cell in cells:
            if 0 <= cell.row < row_count and 0 <= cell.column < max_col:
                matrix[cell.row][cell.column] = cell.text

        has_header = any(cell.is_header for cell in cells) or (row_count > 1)
        if any(cell.row_span > 1 or cell.column_span > 1 for cell in cells):
            warnings.append("table_has_merged_cells")

        return NormalizedTable(
            row_count=row_count,
            column_count=max_col,
            cells=cells,
            rows=matrix,
            has_header_row=has_header,
            is_rtl=rtl,
            confidence=confidence,
            warnings=warnings,
        )

    @staticmethod
    def should_degrade_to_unknown_region(
        table: NormalizedTable | None,
        *,
        min_confidence: float = MIN_TABLE_CONFIDENCE,
    ) -> bool:
        """Return True when a detected table is too unreliable for structured editing."""
        if table is None:
            return True
        if table.confidence < min_confidence:
            return True
        if table.row_count < 1 or table.column_count < 1:
            return True
        non_empty = sum(1 for cell in table.cells if cell.text.strip())
        return non_empty == 0


def table_element_or_unknown(
    table: NormalizedTable | None,
    *,
    page_index: int,
    bbox: list[float],
    requested: list[str],
    source: str,
    engine_version: str,
    fallback_text: str = "",
    confidence: float = 0.0,
    min_table_confidence: float = MIN_TABLE_CONFIDENCE,
) -> dict[str, Any]:
    """Build a Schema v2 table element, degrading unreliable tables to unknown_region safely."""
    safe_bbox = clamp_bbox(bbox)
    if not TableNormalizer.should_degrade_to_unknown_region(
        table, min_confidence=min_table_confidence
    ):
        assert table is not None
        all_text = " ".join(cell.text for cell in table.cells if cell.text)
        return {
            "id": str(uuid.uuid4()),
            "page_index": page_index,
            "type": "table",
            "text": "",
            "original_text": "",
            "language": detect_language(all_text, requested),
            "direction": "rtl" if table.is_rtl else "ltr",
            "confidence": round(max(0.0, min(1.0, table.confidence)), 4),
            "reading_order": 0,
            "bbox": safe_bbox,
            "source": source,
            "engine_version": engine_version,
            "table_data": table.to_v1_dict(),
            "table_v2": table.to_v2_dict(),
            "warnings": list(table.warnings),
        }

    note = normalize_arabic_text(fallback_text)
    warning_code = (
        "low_confidence_table_preserved_as_unknown_region"
        if table is not None and table.confidence < min_table_confidence
        else "unparsed_table_preserved_as_unknown_region"
    )
    return {
        "id": str(uuid.uuid4()),
        "page_index": page_index,
        "type": "unknown_region",
        "text": note,
        "original_text": note,
        "language": detect_language(note, requested),
        "direction": detect_direction(note) if note else "rtl",
        "confidence": round(max(0.0, min(1.0, confidence if table is None else table.confidence)), 4),
        "reading_order": 0,
        "bbox": safe_bbox,
        "source": source,
        "engine_version": engine_version,
        "warnings": [warning_code],
    }


def sort_elements_reading_order(
    elements: list[dict[str, Any]],
    *,
    page_direction: str = "rtl",
    column_gap_threshold: float = 0.08,
) -> list[dict[str, Any]]:
    """Sort elements in natural reading order supporting simple multi-column RTL/LTR layouts.

    Detects wide vs narrow elements: narrow non-overlapping columns are grouped into
    ordered column buckets (right-to-left for RTL pages, left-to-right for LTR pages),
    while full-width headers/footers/tables stay ordered vertically.
    """
    if not elements:
        return []

    def _bbox(item: dict[str, Any]) -> list[float]:
        return clamp_bbox(item.get("bbox"))

    narrow_items: list[dict[str, Any]] = []
    full_width_items: list[dict[str, Any]] = []
    for item in elements:
        x0, _y0, x1, _y1 = _bbox(item)
        if (x1 - x0) <= 0.52:
            narrow_items.append(item)
        else:
            full_width_items.append(item)

    # Check if narrow items form distinct horizontal columns with vertical overlap.
    has_columns = False
    if len(narrow_items) >= 2:
        for i in range(len(narrow_items)):
            a = _bbox(narrow_items[i])
            for j in range(i + 1, len(narrow_items)):
                b = _bbox(narrow_items[j])
                y_overlap = min(a[3], b[3]) - max(a[1], b[1])
                x_gap = max(a[0] - b[2], b[0] - a[2])
                if y_overlap > 0.02 and x_gap >= column_gap_threshold:
                    has_columns = True
                    break
            if has_columns:
                break

    if not has_columns:
        ordered = sorted(
            elements,
            key=lambda item: (
                round(_bbox(item)[1], 3),
                -_bbox(item)[0] if page_direction == "rtl" else _bbox(item)[0],
            ),
        )
    else:
        # Group narrow items by column center (left half vs right half).
        left_col = [it for it in narrow_items if ((_bbox(it)[0] + _bbox(it)[2]) / 2.0) < 0.5]
        right_col = [it for it in narrow_items if ((_bbox(it)[0] + _bbox(it)[2]) / 2.0) >= 0.5]
        left_col.sort(key=lambda it: _bbox(it)[1])
        right_col.sort(key=lambda it: _bbox(it)[1])

        top_span = [it for it in full_width_items if _bbox(it)[1] < min((_bbox(n)[1] for n in narrow_items), default=1.0)]
        bottom_span = [it for it in full_width_items if it not in top_span]
        top_span.sort(key=lambda it: _bbox(it)[1])
        bottom_span.sort(key=lambda it: _bbox(it)[1])

        if page_direction == "rtl":
            ordered = top_span + right_col + left_col + bottom_span
        else:
            ordered = top_span + left_col + right_col + bottom_span

    result: list[dict[str, Any]] = []
    for idx, item in enumerate(ordered):
        copy = dict(item)
        copy["reading_order"] = idx
        result.append(copy)
    return result


def infer_page_direction(elements: list[dict[str, Any]]) -> str:
    rtl_count = sum(1 for el in elements if str(el.get("direction", "")).lower() == "rtl")
    ltr_count = sum(1 for el in elements if str(el.get("direction", "")).lower() == "ltr")
    if rtl_count >= ltr_count and rtl_count > 0:
        return "rtl"
    return "ltr" if ltr_count > 0 else "rtl"


def compute_average_confidence(elements: list[dict[str, Any]]) -> float:
    scores: list[float] = []
    for el in elements:
        raw = el.get("confidence")
        if isinstance(raw, (int, float)) and raw == raw:
            scores.append(max(0.0, min(1.0, float(raw))))
    return round(sum(scores) / len(scores), 4) if scores else 0.0


def element_to_v1_block(element: dict[str, Any]) -> dict[str, Any]:
    """Convert a Schema v2 element to a backward-compatible Schema v1 block."""
    raw_type = str(element.get("type") or "paragraph").lower()
    if raw_type == "unknown_region":
        v1_type = "paragraph"
        raw_text = str(element.get("text") or "").strip()
        prefix = "[منطقة غير مؤكدة / تحتاج مراجعة]"
        text = f"{prefix} {raw_text}".strip() if raw_text else prefix
    elif raw_type == "table":
        v1_type = "table"
        text = ""
    else:
        v1_type = raw_type
        text = str(element.get("text") or "")

    block: dict[str, Any] = {
        "id": element.get("id") or str(uuid.uuid4()),
        "page_index": int(element.get("page_index") or 0),
        "type": v1_type,
        "text": text,
        "original_text": str(element.get("original_text") or text),
        "language": str(element.get("language") or "und"),
        "direction": str(element.get("direction") or "ltr"),
        "confidence": float(element.get("confidence") or 0.0),
        "reading_order": int(element.get("reading_order") or 0),
        "bbox": clamp_bbox(element.get("bbox")),
        "source": str(element.get("source") or "backend"),
    }
    if element.get("engine_version"):
        block["engine_version"] = str(element["engine_version"])
    if v1_type == "table" and isinstance(element.get("table_data"), dict):
        block["table_data"] = element["table_data"]
    elif v1_type == "table" and isinstance(element.get("table_v2"), dict):
        table_v2 = element["table_v2"]
        block["table_data"] = {
            "rows": table_v2.get("rows") or [],
            "has_header_row": bool(table_v2.get("has_header_row", True)),
            "is_rtl": bool(table_v2.get("is_rtl", False)),
        }
    return block


def build_schema_v2_page(
    *,
    page_index: int,
    width: float,
    height: float,
    elements: list[dict[str, Any]],
    source: str,
    engine: str,
    engine_version: str,
    preprocessing_profile: dict[str, Any] | None = None,
    rotation: int = 0,
    error: str | None = None,
    warnings: list[str] | None = None,
    page_id: str | None = None,
) -> dict[str, Any]:
    """Create a canonical Schema v2 page record that also carries v1-compatible `blocks`."""
    direction = infer_page_direction(elements)
    ordered_elements = sort_elements_reading_order(elements, page_direction=direction)
    avg_conf = compute_average_confidence(ordered_elements)
    v1_blocks = [element_to_v1_block(el) for el in ordered_elements]
    collected_warnings = list(warnings or [])
    for el in ordered_elements:
        for w in el.get("warnings") or []:
            if w not in collected_warnings:
                collected_warnings.append(str(w))

    return {
        "id": page_id or str(uuid.uuid4()),
        "schema_version": SCHEMA_VERSION_V2,
        "page_index": page_index,
        "width": float(width),
        "height": float(height),
        "rotation": int(rotation) % 360,
        "direction": direction,
        "source": source,
        "engine": engine,
        "engine_version": engine_version,
        "confidence_avg": avg_conf,
        "preprocessing_profile": preprocessing_profile or {},
        "warnings": collected_warnings,
        "elements": ordered_elements,
        "blocks": v1_blocks,
        "error": error,
    }


def upgrade_page_to_schema_v2(page: dict[str, Any]) -> dict[str, Any]:
    """Upgrade a legacy Schema v1 page dict to Schema v2 without mutating the input."""
    if page.get("schema_version") == SCHEMA_VERSION_V2 and isinstance(page.get("elements"), list):
        return dict(page)

    blocks = page.get("blocks") or []
    elements: list[dict[str, Any]] = []
    for block in blocks:
        el = dict(block)
        el.setdefault("engine_version", str(page.get("engine_version") or page.get("source") or "legacy"))
        if el.get("type") == "table" and isinstance(el.get("table_data"), dict) and "table_v2" not in el:
            td = el["table_data"]
            normalized = TableNormalizer.from_rows(
                td.get("rows") or [],
                confidence=float(el.get("confidence") or 1.0),
                has_header_row=td.get("has_header_row"),
                is_rtl=td.get("is_rtl"),
            )
            if normalized is not None:
                el["table_v2"] = normalized.to_v2_dict()
        elements.append(el)

    return build_schema_v2_page(
        page_index=int(page.get("page_index") or 0),
        width=float(page.get("width") or 0.0),
        height=float(page.get("height") or 0.0),
        elements=elements,
        source=str(page.get("source") or "legacy"),
        engine=str(page.get("engine") or page.get("source") or "legacy"),
        engine_version=str(page.get("engine_version") or "1.0"),
        preprocessing_profile=page.get("preprocessing_profile") or {},
        rotation=int(page.get("rotation") or 0),
        error=page.get("error"),
        warnings=page.get("warnings") or [],
        page_id=page.get("id"),
    )


def strip_page_to_schema_v1(page: dict[str, Any]) -> dict[str, Any]:
    """Return a clean Schema v1 payload for legacy clients and existing contract tests."""
    blocks = page.get("blocks")
    if not isinstance(blocks, list):
        elements = page.get("elements") or []
        blocks = [element_to_v1_block(el) for el in elements]
    return {
        "id": page.get("id") or str(uuid.uuid4()),
        "page_index": int(page.get("page_index") or 0),
        "width": float(page.get("width") or 0.0),
        "height": float(page.get("height") or 0.0),
        "source": str(page.get("source") or "unprocessed"),
        "blocks": blocks,
        "error": page.get("error"),
    }


def safe_strip_html(text: str) -> str:
    """Remove HTML tags if an OCR engine emits inline markup inside text fields."""
    return html.unescape(re.sub(r"<[^>]+>", " ", text)).strip()
