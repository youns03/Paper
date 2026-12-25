# Dependency and model license review

| Component | License | Distribution impact |
|---|---|---|
| FastAPI / Starlette | MIT | Preserve notices. |
| Uvicorn | BSD-3-Clause | Preserve notices. |
| python-multipart | Apache-2.0 | Preserve notices. |
| pdfplumber | MIT | Permissive PDF text/table extraction dependency. |
| pdfminer.six | MIT | Transitive PDF parsing dependency; preserve notices. |
| pypdfium2 | Apache-2.0 / BSD-3-Clause | Binary wheels include PDFium and additional dependency notices; ship the notices from the selected wheel/build. |
| PDFium | BSD-style license plus bundled dependency notices | Review the exact pypdfium2 wheel's bundled license directory for distribution. |
| Pillow | HPND / Pillow License | Include the license notice when redistributing. |
| ReportLab (test fixtures) | BSD | Test-only fixture generation dependency in this repository's current requirements. |
| pytesseract | BSD-3-Clause | Python wrapper only; does not contain OCR weights. |
| Tesseract OCR and ara/fra/eng trained data | Apache-2.0 | System packages must retain their notices. |
| PaddlePaddle / PaddleOCR 3.x / PP-StructureV3 (optional profile) | Apache-2.0 (code) | Review each downloaded pretrained model weight card separately before commercial redistribution; store models in `PAPER_MODEL_DIR`. |
| OpenCV headless (`opencv-python-headless`) | Apache-2.0 | Optional preprocessing dependency; preserve notices and bundled wheel licenses. |
| NumPy | BSD-3-Clause | Optional preprocessing/OCR dependency; preserve notices. |
| Surya OCR (optional fallback adapter) | Apache-2.0 (code) — **weights vary** | Code and pretrained model weights may carry separate licensing terms (e.g., modified AI Pubs / commercial restrictions). Do NOT ship Surya weights commercially without verifying the exact model version's license. |
| QARI-OCR / Baseer (not integrated) | Research / benchmark-only | Reserved for offline benchmark evaluation only pending explicit license and hardware review. |

PyMuPDF was removed from the runtime code and requirements to avoid its AGPL-3.0 / commercial dual-license distribution question. This is a technical dependency review, not legal advice. Verify all transitive and binary-wheel notices before shipping the backend.
