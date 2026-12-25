# Paper — Waraq Studio (Self-Hosted Edition)

تطبيق **Android Native** متكامل ومنظومة **Backend ذاتية الاستضافة** لمعالجة مستندات PDF والصور العربية والفرنسية والإنجليزية دون أي اعتماد على خدمات OCR سحابية مدفوعة أو واجهات خارجية مغلقة.

## بنية التشغيل

- **Android (`app/`)**: Kotlin، Jetpack Compose، Material 3، Room، DataStore، WorkManager، وPdfBox-Android (Apache-2.0) لاستخراج طبقة النص الرقمي محليًا.
- **Self-Hosted Backend (`backend/`)**: FastAPI، SQLite، `pdfplumber`، `pypdfium2` (دون PyMuPDF)، ومجموعة وحدات معيارية:
  - `document_intelligence.py` — العربية وBiDi وRTL، تطبيع الجداول (`TableNormalizer` مع `row_span`/`column_span`)، ترتيب القراءة متعدد الأعمدة، وتوافق Schema v2/v1.
  - `preprocessing.py` — حساب DPI ومقياس التصيير وتهيئة الصور لـ PaddleOCR وTesseract.
  - `ocr_engine.py` — محول `PaddleOcrEngine` (PP-StructureV3 الأساسي)، `TesseractEngine` (احتياطي CPU)، `SuryaFallbackEngine` (اختياري بعد التحقق من تراخيص الأوزان)، و`OcrDispatcher`.
  - `reconstruction.py` — تصدير HTML آمن (`html.escape` لمنع XSS) وMarkdown وJSON v2.
- **الأمان**: تخزين رمز الوصول `PAPER_API_TOKEN` مشفّرًا على Android عبر Keystore، فرض HTTPS في إصدار Release، مصادقة Bearer بمقارنة ثابتة الزمن (`hmac.compare_digest`)، واستعلامات SQLite مُعامَلة.

## إعداد الخادم الذاتي والنماذج

1. انتقل إلى `backend/` وانسخ `.env.example` إلى `.env` واضبط:
   - `PAPER_API_TOKEN` (رمز عشوائي طويل إلزامي).
   - `PAPER_REQUIRE_AUTH=1`.
   - `PAPER_MODEL_DIR=/var/lib/paper/models` (حجم تخزين دائم لحفظ النماذج محليًا).
   - `PAPER_OFFLINE_MODELS=1` (اختياري لمنع أي تحميل غير متوقع أثناء وقت التشغيل).
2. للتشغيل مع **PaddleOCR / PP-StructureV3** (الموصى به للعربية والجداول والتخطيط):
   ```bash
   cd backend
   docker compose -f compose.yaml up --build
   ```
   (راجع `backend/Dockerfile.paddle` و`backend/requirements-ocr-paddle.txt`).
3. للتشغيل مع **Tesseract OCR** (بديل CPU خفيف): استخدم `backend/Dockerfile`.
4. في تطبيق Android: افتح **الإعدادات ← خادم Paper الذاتي**، أدخل عنوان الخادم و`PAPER_API_TOKEN`، ثم اضغط **اختبار الاتصال وفحص المحرك** للتحقق من `/health` و`/v1/session` و`/v1/engines`.

## المستندات الطويلة والاستئناف

- يستورد التطبيق PDF ويحفظ المشروع في Room قبل جدولة المعالجة في WorkManager.
- تُحفظ حالة كل صفحة داخل `job_pages` في SQLite على الخادم (مع تسجيل `engine` و`model` و`confidence_avg` لكل صفحة وعلى مستوى المهمة).
- لا يتم الاحتفاظ بملف PDF كامل أو كافة الصفحات في الذاكرة دفعة واحدة؛ تُعالج صفحةً تلو الأخرى مع إغلاق موارد `pdfplumber` و`pypdfium2` فورًا.
- إغلاق التطبيق أو انقطاع الشبكة لا يلغي المهمة الجارية على الخادم؛ عند إعادة الفتح أو الاستئناف يعيد التطبيق الاتصال بنفس المهمة (`backendDocumentId` / `backendJobId`) دون إعادة الرفع.
- الإيقاف الصريح من المستخدم فقط يستدعي `pause`.

## إعادة الصياغة والتدقيق اللغوي (مفتوح المصدر)

بما أن المشروع مستقل بالكامل عن الخدمات السحابية المغلقة، فإن **إعادة الصياغة التلقائية معطّلة حاليًا** لتجنّب توليد نصوص مضللة أو غير موثوقة. لتحقيق هذه الميزة ذاتيًا مستقبلًا يمكن ربط الخادم بمحرك لغوي محلي مفتوح المصدر مثل:
- **Ollama** أو **vLLM** مع نماذج عربية متعددة اللغات مثل **Qwen 2.5** أو **Aya Expanse** أو **Llama 3**.

## الاختبارات

اختبارات Backend المستقلة (Python stdlib — لا تتطلب Docker أو GPU):
```bash
python3 -m py_compile backend/app/*.py
python3 -m unittest discover -s backend/tests -p "test_self_hosted_pipeline.py" -v
```

اختبارات Backend الكاملة (على بيئة Docker / Linux مع الاعتماديات):
```bash
cd backend
pip install -r requirements-dev.txt
pytest -q
```

اختبارات Android:
```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```
