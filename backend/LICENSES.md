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

PyMuPDF was removed from the runtime code and requirements to avoid its AGPL-3.0 / commercial dual-license distribution question. This is a technical dependency review, not legal advice. Verify all transitive and binary-wheel notices before shipping the backend.
