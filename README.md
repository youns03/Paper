# Paper — Waraq Studio

منظومة لمعالجة المستندات وتحريرها: تطبيق **Android Native** (Kotlin + Jetpack Compose) لاستيراد PDF/صور وتحرير النص المستخرج وتصديره، وخدمة **Backend** مستقلة (Python/FastAPI) لاستخراج النص الرقمي من PDF وOCR للصفحات الممسوحة ضوئياً، مع أولوية كاملة للعربية وRTL.

## البنية

```
Paper/
├── app/        تطبيق Android (Kotlin/Compose, Room, DataStore)
├── backend/    خدمة FastAPI لاستخراج النص وOCR (PyMuPDF + Tesseract)
└── docs/       وثائق معمارية
```

## تدفق المعالجة

1. يستورد التطبيق ملف PDF (أو صوراً تُحوّل إلى PDF) ويفحصه محلياً.
2. تُصيَّر الصفحات وتُصنّف، ثم تُحسّن الصور محلياً (تباين/حدة).
3. تُرفع الملفات **مرة واحدة** إلى الـBackend (`POST /documents`)، ويبدأ تحليل غير متزامن (`POST /documents/{id}/analyze`)، ويتابع التطبيق تقدّم المهمة (`GET /jobs/{id}`).
4. يجلب التطبيق البنية المنظمة (`GET /documents/{id}/structure`: صفحات، كتل نصية، إحداثيات normalized، ثقة، ترتيب قراءة، لغة/اتجاه، مصدر) ويحوّلها إلى نماذج `DocumentPage`/`DocumentBlock` القابلة للتحرير.
5. تُحفظ النتيجة محلياً (Room) مع سجل إصدارات، وتدعم أوضاع `PRESERVE_ORIGINAL` و`HYBRID_MODERN` و`FULL_REDESIGN`، والتصدير إلى PDF/DOCX/HTML/Markdown/JSON.

عند تعذّر الاتصال بالخادم أو فشل التحليل، تفشل مرحلة OCR **بصراحة** برسالة عربية واضحة — لا تُنشأ نتائج تجريبية/وهمية أبداً.

## تشغيل الـBackend

```bash
cd backend
python -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
# يتطلب Tesseract مع بيانات ara/fra/eng على النظام
PAPER_DATA_DIR=./data uvicorn app.main:app --host 0.0.0.0 --port 8000
```

أو عبر Docker من مجلد `backend/`:

```bash
docker build -t paper-document-api .
docker run --rm -p 8000:8000 -v "$PWD/data:/var/lib/paper" paper-document-api
```

## ربط Android بالـBackend

- في التطبيق: **الإعدادات ← خادم معالجة المستندات (Backend)** — أدخل عنوان الخادم، احفظه، ثم اختبر الاتصال (`GET /health`).
- المحاكي (Emulator): `http://10.0.2.2:8000` (الافتراضي).
- جهاز حقيقي على نفس الشبكة: `http://192.168.x.x:8000` أثناء التطوير.
- الإنتاج: رابط `https://…` إلزامي — يُرفض `http://` للعناوين العامة. تُحفظ القيمة بعد التحقق في DataStore.

## الاختبارات

- الـBackend: `cd backend && pytest -q` (استخراج نص حقيقي، تحقق من المحتوى، عقد البنية، الحذف، وOCR إنجليزي عند توفر Tesseract).
- Android: `./gradlew :app:testDebugUnitTest` (تحويلات DTO→نماذج، تحقق عنوان الخادم) و`./gradlew :app:assembleDebug`.

GitHub Actions (`.github/workflows/ci.yml`) يشغّل اختبارات الـBackend وبناء Android على كل PR إلى `main`.

## التراخيص

- Android/Compose/Room/DataStore/Retrofit/OkHttp/Moshi — Apache-2.0.
- FastAPI/Uvicorn/httpx/pytest — MIT/BSD. Pillow — HPND. pytesseract — BSD-3-Clause. Tesseract وبيانات اللغات — Apache-2.0.
- **PyMuPDF — AGPL-3.0/commercial dual license**: راجِع الترخيص قبل أي توزيع مغلق المصدر.
- خطوط IBM Plex/Cairo/Amiri — SIL OFL 1.1.

## حدود المرحلة الحالية

- الـBackend نموذج أولي: SQLite + مهام خلفية داخل العملية (ليست قائمة انتظار دائمة)، دون مصادقة/TLS/retention تلقائي — لا يُعرّض للإنترنت العام كما هو.
- استخراج التخطيط والجداول متقدم حالياً عبر كتل نصية/عناوين؛ تحليل الجداول والخلايا وإعادة ترتيب القراءة ثنائي الأعمدة في مراحل لاحقة.
- إعادة الصياغة عبر الذكاء الاصطناعي غير مفعّلة في الخادم بعد؛ يبلّغ التطبيق عن ذلك بصراحة.
