"""Page preprocessing pipeline tuned to preserve Arabic dots and diacritics.

Heavy imaging libraries (Pillow / OpenCV / NumPy) are imported lazily so pure-Python
helpers such as DPI/scale calculation can be unit-tested in bare environments.
"""
from __future__ import annotations

from dataclasses import asdict, dataclass, field
from typing import Any

DEFAULT_TARGET_DPI = 250
MIN_TARGET_DPI = 150
MAX_TARGET_DPI = 300
MAX_RENDER_LONG_SIDE_PX = 3500


@dataclass
class PreprocessingProfile:
    """Metadata describing preprocessing applied to a page image before OCR."""

    name: str = "arabic_mild_v1"
    target_dpi: int = DEFAULT_TARGET_DPI
    render_scale: float = 2.0
    rotation_degrees: int = 0
    deskew_angle: float = 0.0
    grayscale: bool = False
    autocontrast_cutoff: int = 0
    denoise_mode: str = "none"
    applied_steps: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def compute_render_scale(
    page_width_pt: float,
    page_height_pt: float,
    *,
    target_dpi: int = DEFAULT_TARGET_DPI,
    max_long_side_px: int = MAX_RENDER_LONG_SIDE_PX,
) -> float:
    """Compute PDF render scale factor targeting 200-300 DPI while capping memory usage."""
    clamped_dpi = max(MIN_TARGET_DPI, min(MAX_TARGET_DPI, int(target_dpi)))
    base_scale = clamped_dpi / 72.0
    long_side_pt = max(float(page_width_pt), float(page_height_pt), 1.0)
    projected_px = long_side_pt * base_scale
    if projected_px > max_long_side_px:
        return round(max(1.0, max_long_side_px / long_side_pt), 4)
    return round(base_scale, 4)


def preprocess_page_image(
    image: Any,
    *,
    for_tesseract: bool = False,
    target_dpi: int = DEFAULT_TARGET_DPI,
    enable_optional_deskew: bool = True,
) -> tuple[Any, PreprocessingProfile]:
    """Return a mildly normalized copy of *image* without mutating the original.

    For Arabic scans, aggressive hard thresholding is intentionally avoided because
    it erases diacritics (tashkeel) and thin dot marks on letters such as ن/ب/ت/ث/ي.
    """
    from PIL import ImageOps  # Lazy import

    profile = PreprocessingProfile(
        name="arabic_tesseract_mild_v1" if for_tesseract else "arabic_layout_mild_v1",
        target_dpi=max(MIN_TARGET_DPI, min(MAX_TARGET_DPI, int(target_dpi))),
    )

    working = image.convert("RGB")

    # Apply EXIF orientation when present on camera-captured images.
    exif_corrected = ImageOps.exif_transpose(working)
    if exif_corrected is not working:
        profile.applied_steps.append("exif_transpose")
        working = exif_corrected

    # Optional mild deskew via OpenCV/NumPy only when installed and explicitly enabled.
    if enable_optional_deskew:
        deskewed, angle = _try_opencv_deskew(working)
        if deskewed is not None and abs(angle) >= 0.4:
            working = deskewed
            profile.deskew_angle = round(angle, 2)
            profile.applied_steps.append(f"deskew:{profile.deskew_angle}deg")

    if for_tesseract:
        gray = ImageOps.grayscale(working)
        normalized = ImageOps.autocontrast(gray, cutoff=1)
        profile.grayscale = True
        profile.autocontrast_cutoff = 1
        profile.applied_steps.extend(["grayscale", "autocontrast_1pct"])
        return normalized, profile

    # Layout/table OCR engines (e.g., PaddleOCR PP-StructureV3) benefit from color cues.
    normalized_rgb = ImageOps.autocontrast(working, cutoff=0)
    profile.grayscale = False
    profile.autocontrast_cutoff = 0
    profile.applied_steps.append("rgb_preserve_color")
    return normalized_rgb, profile


def _try_opencv_deskew(image: Any) -> tuple[Any | None, float]:
    """Estimate tiny scan skew using OpenCV when available; gracefully skip otherwise."""
    try:
        import cv2  # type: ignore[import-not-found]
        import numpy as np  # type: ignore[import-not-found]
        from PIL import Image
    except ImportError:
        return None, 0.0

    try:
        rgb = np.array(image)
        gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
        inverted = cv2.bitwise_not(gray)
        _, thresh = cv2.threshold(inverted, 0, 255, cv2.THRESH_BINARY | cv2.THRESH_OTSU)
        coords = np.column_stack(np.where(thresh > 0))
        if len(coords) < 200:
            return None, 0.0
        angle = float(cv2.minAreaRect(coords)[-1])
        if angle < -45.0:
            angle = -(90.0 + angle)
        else:
            angle = -angle
        # Clamp to small scan skews; larger rotations need orientation classification.
        if abs(angle) > 12.0:
            return None, 0.0
        h, w = rgb.shape[:2]
        matrix = cv2.getRotationMatrix2D((w / 2.0, h / 2.0), angle, 1.0)
        rotated = cv2.warpAffine(
            rgb,
            matrix,
            (w, h),
            flags=cv2.INTER_CUBIC,
            borderMode=cv2.BORDER_REPLICATE,
        )
        return Image.fromarray(rotated), angle
    except Exception:
        return None, 0.0
