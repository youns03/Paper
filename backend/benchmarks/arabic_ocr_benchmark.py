from __future__ import annotations

import csv
import json
import os
import re
import statistics
import subprocess
import time
import unicodedata
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, ImageFilter, ImageOps
import pytesseract
from pytesseract import Output

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "artifacts"
FONT = Path(os.getenv("PAPER_BENCHMARK_FONT", "/usr/share/fonts/truetype/noto/NotoNaskhArabic-Bold.ttf"))

CASES = [
    {
        "id": "clear_paragraph",
        "text": "هذا اختبار عربي مضبوط لقياس جودة التعرف على النصوص. يجب أن يحافظ النظام على الكلمات وترتيبها دون قلب الحروف.",
        "kind": "clear",
    },
    {
        "id": "diacritics",
        "text": "إِنَّ العِلْمَ نُورٌ، وَالتَّعَلُّمَ طَرِيقٌ إِلَى النَّجَاحِ.",
        "kind": "diacritics",
    },
    {
        "id": "mixed_languages",
        "text": "رقم الملف: AR-2026-0042، الحالة: Validé، والمبلغ ١٢٥٠٫٥٠ ريال.",
        "kind": "mixed",
    },
    {
        "id": "names_and_dates",
        "text": "السيدة مريم أحمد — تاريخ الإصدار: 23/12/2026 — البريد: test@example.com",
        "kind": "mixed",
    },
    {
        "id": "rtl_punctuation",
        "text": "قال المدير: «نراجع النتائج أولاً، ثم نقرر الخطوة التالية».",
        "kind": "punctuation",
    },
    {
        "id": "invoice_lines",
        "text": "فاتورة رقم ٧٨١\nالوصف: خدمات معالجة المستندات\nالإجمالي: ٣٥٠٫٠٠ درهم",
        "kind": "invoice",
    },
    {
        "id": "low_contrast",
        "text": "هذه عينة منخفضة التباين لاختبار أثر جودة الصورة على التعرف العربي.",
        "kind": "low_contrast",
    },
    {
        "id": "small_text",
        "text": "النص العربي الصغير قد يفقد النقاط والتشكيل وبعض علامات الترقيم.",
        "kind": "small",
    },
]


def normalize(text: str) -> str:
    text = unicodedata.normalize("NFC", text).replace("\u0640", "")
    return re.sub(r"\s+", " ", text).strip()


def without_diacritics(text: str) -> str:
    return "".join(ch for ch in text if not (0x064B <= ord(ch) <= 0x065F))


def distance(a: str, b: str) -> int:
    previous = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        current = [i]
        for j, cb in enumerate(b, 1):
            current.append(min(current[-1] + 1, previous[j] + 1, previous[j - 1] + (ca != cb)))
        previous = current
    return previous[-1]


def cer(reference: str, hypothesis: str) -> float:
    return distance(reference, hypothesis) / max(len(reference), 1)


def wer(reference: str, hypothesis: str) -> float:
    return distance(reference.split(), hypothesis.split()) / max(len(reference.split()), 1)


def render(case: dict, path: Path) -> None:
    small = case["kind"] == "small"
    font_size = 42 if not small else 25
    font = ImageFont.truetype(str(FONT), font_size)
    lines = case["text"].splitlines()
    # Keep a generous canvas so the right-anchored RTL line is never clipped.
    image = Image.new("RGB", (3200, max(260, 150 + len(lines) * (font_size + 35))), "white")
    draw = ImageDraw.Draw(image)
    y = 70
    for line in lines:
        draw.text((3000, y), line, font=font, fill=(30, 30, 30), anchor="ra", direction="rtl", language="ar")
        y += font_size + 35
    if case["kind"] == "low_contrast":
        image = ImageOps.autocontrast(image, cutoff=0)
        image = Image.blend(image, Image.new("RGB", image.size, (235, 235, 235)), 0.55)
        image = image.filter(ImageFilter.GaussianBlur(0.35))
    image.save(path)


def run_one(image_path: Path, languages: str, psm: int) -> tuple[str, float, float]:
    started = time.perf_counter()
    data = pytesseract.image_to_data(
        Image.open(image_path), lang=languages, config=f"--psm {psm}", output_type=Output.DICT
    )
    elapsed_ms = (time.perf_counter() - started) * 1000
    parts = []
    confidences = []
    for text, confidence in zip(data.get("text", []), data.get("conf", [])):
        if text.strip():
            parts.append(text)
            try:
                value = float(confidence)
                if value >= 0:
                    confidences.append(value)
            except (TypeError, ValueError):
                pass
    return normalize(" ".join(parts)), statistics.mean(confidences) / 100 if confidences else 0.0, elapsed_ms


def main() -> None:
    if not FONT.exists():
        raise SystemExit(f"Font not found: {FONT}")
    OUT.mkdir(parents=True, exist_ok=True)
    configs = [("ara", 6), ("ara+fra+eng", 6), ("ara", 3)]
    rows = []
    for case in CASES:
        image_path = OUT / f"{case['id']}.png"
        render(case, image_path)
        reference = normalize(case["text"])
        reference_no_marks = normalize(without_diacritics(case["text"]))
        for languages, psm in configs:
            hypothesis, confidence, elapsed_ms = run_one(image_path, languages, psm)
            rows.append(
                {
                    "case": case["id"],
                    "kind": case["kind"],
                    "languages": languages,
                    "psm": psm,
                    "reference": reference,
                    "hypothesis": hypothesis,
                    "cer": round(cer(reference, hypothesis), 6),
                    "cer_without_diacritics": round(cer(reference_no_marks, without_diacritics(hypothesis)), 6),
                    "wer": round(wer(reference, hypothesis), 6),
                    "exact_normalized": reference == hypothesis,
                    "confidence": round(confidence, 6),
                    "elapsed_ms": round(elapsed_ms, 2),
                }
            )
    (OUT / "results.json").write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")
    with (OUT / "results.csv").open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    summary = {}
    for config in {(r["languages"], r["psm"]) for r in rows}:
        selected = [r for r in rows if (r["languages"], r["psm"]) == config]
        summary[f"{config[0]}_psm{config[1]}"] = {
            "cases": len(selected),
            "mean_cer": round(statistics.mean(r["cer"] for r in selected), 6),
            "mean_cer_without_diacritics": round(statistics.mean(r["cer_without_diacritics"] for r in selected), 6),
            "mean_wer": round(statistics.mean(r["wer"] for r in selected), 6),
            "exact_rate": round(sum(r["exact_normalized"] for r in selected) / len(selected), 6),
            "mean_confidence": round(statistics.mean(r["confidence"] for r in selected), 6),
            "mean_elapsed_ms": round(statistics.mean(r["elapsed_ms"] for r in selected), 2),
        }
    (OUT / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
