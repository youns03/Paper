"""Pure-Python Document Reconstruction Engine for editable RTL/LTR outputs.

Converts Schema v2 (or v1) structured documents into:
- Editable HTML (strictly escaped against XSS, print-ready A4/Letter CSS, rowspan/colspan tables)
- Markdown (preserving headings, tables, reading order, and unknown_region warnings)
- JSON manifest (including provenance, engine version, confidence, and warnings)
"""
from __future__ import annotations

import html
import json
from typing import Any

from .document_intelligence import (
    SCHEMA_VERSION_V2,
    TableNormalizer,
    upgrade_page_to_schema_v2,
)


def _normalize_document_v2(document: dict[str, Any], pages: list[dict[str, Any]]) -> dict[str, Any]:
    v2_pages = [upgrade_page_to_schema_v2(p) for p in pages]
    return {
        "schema_version": SCHEMA_VERSION_V2,
        "document_id": str(document.get("id") or document.get("document_id") or ""),
        "source_filename": str(document.get("filename") or document.get("source_filename") or "document"),
        "page_count": int(document.get("page_count") or len(v2_pages)),
        "pages": v2_pages,
    }


def reconstruct_html(document: dict[str, Any], pages: list[dict[str, Any]]) -> str:
    """Render an editable, printable, XSS-safe HTML document from Schema v2 pages."""
    doc = _normalize_document_v2(document, pages)
    title = html.escape(doc["source_filename"], quote=True)
    doc_dir = "rtl"
    if doc["pages"]:
        rtl_pages = sum(1 for p in doc["pages"] if p.get("direction") == "rtl")
        doc_dir = "rtl" if rtl_pages >= len(doc["pages"]) / 2 else "ltr"

    parts: list[str] = [
        "<!doctype html>",
        f'<html lang="ar" dir="{doc_dir}">',
        "<head>",
        '<meta charset="utf-8">',
        '<meta name="viewport" content="width=device-width, initial-scale=1">',
        f"<title>{title}</title>",
        "<style>",
        "body{font-family:'IBM Plex Sans Arabic','Cairo','Noto Sans Arabic',system-ui,sans-serif;line-height:1.75;color:#17211d;background:#f7f5f0;margin:0;padding:24px;}",
        ".doc-page{max-width:820px;margin:0 auto 24px;padding:36px 40px;background:#fff;border:1px solid #d9d6cc;border-radius:12px;box-sizing:border-box;page-break-after:always;}",
        ".page-meta{font-size:12px;color:#5f6b66;border-bottom:1px solid #ece8df;padding-bottom:8px;margin-bottom:18px;display:flex;justify-content:space-between;}",
        "h1{font-size:24px;margin:16px 0 10px;} h2{font-size:19px;margin:14px 0 8px;} h3{font-size:16px;margin:12px 0 6px;}",
        "p{margin:8px 0;white-space:pre-wrap;}",
        "table{width:100%;border-collapse:collapse;margin:14px 0;font-size:14px;}",
        "th,td{border:1px solid #b9c2bd;padding:8px 10px;text-align:start;vertical-align:top;}",
        "th{background:#edf3f0;font-weight:700;}",
        ".unknown-region{border:1px dashed #b45309;background:#fffbeb;color:#78350f;padding:10px 12px;border-radius:8px;margin:12px 0;font-size:13px;}",
        ".image-placeholder{border:1px solid #cbd5e1;background:#f8fafc;color:#475569;padding:10px 12px;border-radius:8px;margin:12px 0;font-size:13px;}",
        ".header-el,.footer-el{font-size:12px;color:#64748b;}",
        "@media print{body{background:#fff;padding:0;}.doc-page{border:none;border-radius:0;margin:0;max-width:none;padding:16mm;}}",
        "</style>",
        "</head>",
        "<body>",
    ]

    for page in doc["pages"]:
        p_idx = int(page.get("page_index") or 0) + 1
        p_dir = "rtl" if page.get("direction") == "rtl" else "ltr"
        engine = html.escape(str(page.get("engine") or page.get("source") or "unknown"))
        conf_pct = round(float(page.get("confidence_avg") or 0.0) * 100)
        parts.append(f'<section class="doc-page" dir="{p_dir}" data-page="{p_idx}">')
        parts.append(
            f'<div class="page-meta"><span>صفحة {p_idx}</span>'
            f'<span>{engine} • ثقة {conf_pct}%</span></div>'
        )
        for el in page.get("elements") or []:
            parts.append(_render_element_html(el))
        parts.append("</section>")

    parts.append("</body></html>")
    return "\n".join(parts)


def _render_element_html(element: dict[str, Any]) -> str:
    el_type = str(element.get("type") or "paragraph").lower()
    el_dir = "rtl" if str(element.get("direction") or "").lower() == "rtl" else "ltr"
    safe_text = html.escape(str(element.get("text") or ""))

    if el_type == "table":
        return _render_table_html(element)
    if el_type == "unknown_region":
        warnings = html.escape(", ".join(str(w) for w in (element.get("warnings") or ["needs_review"])))
        body = f"<div>{safe_text}</div>" if safe_text else ""
        return (
            f'<div class="unknown-region" dir="{el_dir}">'
            f"<strong>منطقة غير مؤكدة / تحتاج مراجعة ({warnings})</strong>{body}</div>"
        )
    if el_type == "image":
        label = safe_text or "صورة أو شكل محفوظ في التخطيط الأصلي"
        return f'<div class="image-placeholder" dir="{el_dir}">{label}</div>'
    if el_type in {"heading", "heading_1", "h1"}:
        return f'<h1 dir="{el_dir}">{safe_text}</h1>'
    if el_type in {"heading_2", "h2"}:
        return f'<h2 dir="{el_dir}">{safe_text}</h2>'
    if el_type in {"heading_3", "h3"}:
        return f'<h3 dir="{el_dir}">{safe_text}</h3>'
    if el_type == "header":
        return f'<div class="header-el" dir="{el_dir}">{safe_text}</div>'
    if el_type == "footer":
        return f'<div class="footer-el" dir="{el_dir}">{safe_text}</div>'
    if el_type == "footnote":
        return f'<p class="footer-el" dir="{el_dir}">{safe_text}</p>'
    return f'<p dir="{el_dir}">{safe_text}</p>'


def _render_table_html(element: dict[str, Any]) -> str:
    table_v2 = element.get("table_v2")
    if not isinstance(table_v2, dict) and isinstance(element.get("table_data"), dict):
        td = element["table_data"]
        normalized = TableNormalizer.from_rows(
            td.get("rows") or [],
            confidence=float(element.get("confidence") or 1.0),
            has_header_row=td.get("has_header_row"),
            is_rtl=td.get("is_rtl"),
        )
        table_v2 = normalized.to_v2_dict() if normalized else None

    if not isinstance(table_v2, dict):
        return _render_element_html({**element, "type": "unknown_region"})

    t_dir = "rtl" if table_v2.get("is_rtl") else "ltr"
    cells = table_v2.get("cells") or []
    rows_by_index: dict[int, list[dict[str, Any]]] = {}
    for cell in cells:
        rows_by_index.setdefault(int(cell.get("row") or 0), []).append(cell)

    html_lines = [f'<table dir="{t_dir}">']
    for r_idx in sorted(rows_by_index.keys()):
        html_lines.append("<tr>")
        for cell in sorted(rows_by_index[r_idx], key=lambda c: int(c.get("column") or 0)):
            tag = "th" if cell.get("is_header") else "td"
            attrs: list[str] = []
            r_span = int(cell.get("row_span") or 1)
            c_span = int(cell.get("column_span") or 1)
            if r_span > 1:
                attrs.append(f'rowspan="{r_span}"')
            if c_span > 1:
                attrs.append(f'colspan="{c_span}"')
            c_dir = "rtl" if str(cell.get("direction") or "").lower() == "rtl" else t_dir
            attrs.append(f'dir="{c_dir}"')
            attr_str = " " + " ".join(attrs)
            html_lines.append(f"<{tag}{attr_str}>{html.escape(str(cell.get('text') or ''))}</{tag}>")
        html_lines.append("</tr>")
    html_lines.append("</table>")
    return "\n".join(html_lines)


def reconstruct_markdown(document: dict[str, Any], pages: list[dict[str, Any]]) -> str:
    """Render clean Markdown preserving headings, tables, and review warnings."""
    doc = _normalize_document_v2(document, pages)
    lines: list[str] = [f"# {doc['source_filename']}", ""]
    for page in doc["pages"]:
        p_idx = int(page.get("page_index") or 0) + 1
        lines.append(f"<!-- Page {p_idx} | source={page.get('source')} | engine={page.get('engine')} -->")
        lines.append("")
        for el in page.get("elements") or []:
            el_type = str(el.get("type") or "paragraph").lower()
            text = str(el.get("text") or "").strip()
            if el_type == "table":
                table_md = _render_table_markdown(el)
                lines.append(table_md)
                lines.append("")
            elif el_type == "unknown_region":
                warnings = ", ".join(str(w) for w in (el.get("warnings") or ["needs_review"]))
                lines.append(f"> **[منطقة غير مؤكدة: {warnings}]** {text}".strip())
                lines.append("")
            elif el_type in {"heading", "heading_1", "h1"}:
                lines.append(f"# {text}")
                lines.append("")
            elif el_type in {"heading_2", "h2"}:
                lines.append(f"## {text}")
                lines.append("")
            elif el_type in {"heading_3", "h3"}:
                lines.append(f"### {text}")
                lines.append("")
            elif el_type == "image":
                lines.append(f"![{text or 'Image'}]()")
                lines.append("")
            elif text:
                lines.append(text)
                lines.append("")
    return "\n".join(lines).strip() + "\n"


def _render_table_markdown(element: dict[str, Any]) -> str:
    table_v2 = element.get("table_v2") or {}
    rows = table_v2.get("rows") or (element.get("table_data") or {}).get("rows") or []
    if not rows:
        return "> **[جدول غير قابل للتحويل]**"
    col_count = max(len(r) for r in rows)
    def _escape_cell(value: Any) -> str:
        return str(value or "").replace("|", "\\|").replace("\n", " ").strip()

    md_lines: list[str] = []
    padded = [list(r) + [""] * (col_count - len(r)) for r in rows]
    md_lines.append("| " + " | ".join(_escape_cell(c) for c in padded[0]) + " |")
    md_lines.append("| " + " | ".join("---" for _ in range(col_count)) + " |")
    for row in padded[1:]:
        md_lines.append("| " + " | ".join(_escape_cell(c) for c in row) + " |")
    if table_v2.get("warnings"):
        md_lines.append("")
        md_lines.append(f"> *تحذير بنية الجدول: {', '.join(str(w) for w in table_v2['warnings'])}*")
    return "\n".join(md_lines)


def reconstruct_json(document: dict[str, Any], pages: list[dict[str, Any]]) -> str:
    """Serialize normalized Schema v2 document with provenance."""
    doc = _normalize_document_v2(document, pages)
    return json.dumps(doc, ensure_ascii=False, indent=2)
