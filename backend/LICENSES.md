# Dependency and model license review

| Component | License | Distribution impact |
|---|---|---|
| FastAPI / Starlette | MIT | Permissive runtime dependency. |
| Uvicorn | BSD-3-Clause | Permissive runtime dependency. |
| python-multipart | Apache-2.0 | Permissive runtime dependency. |
| Pillow | HPND / Pillow License | Include the license notice when redistributing. |
| pytesseract | Apache-2.0 | Python wrapper only; does not contain OCR weights. |
| Tesseract OCR and `ara`, `fra`, `eng` trained data | Apache-2.0 | System packages must retain their notices. Accuracy is not guaranteed by the license. |
| PyMuPDF | AGPL-3.0 or commercial | This is the blocking distribution decision. A closed-source or non-AGPL distribution must obtain the commercial license or replace the PDF engine after a quality/legal review. |

The repository does not bundle PaddleOCR, EasyOCR, Docling, MinerU, or model weights. Their licenses and model terms must be reviewed separately before adoption. No OCR accuracy claim is made by this inventory.
