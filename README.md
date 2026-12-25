# Paper — Waraq Studio (Android Native, Local Processing)

تطبيق Android Native لمعالجة مستندات PDF والصور العربية والفرنسية والإنجليزية. الاتجاه المعماري المعتمد هو أن تبقى معالجة المستندات والتخزين والتحرير والتصدير على الهاتف، دون Gemini أو خادم Paper إلزامي أو API سحابي.

> **حالة التنفيذ:** يحتوي التطبيق على مكونات محلية فعلية، لكن لا ينبغي اعتبار جميع الوظائف مكتملة أو اعتبار دقة OCR العربية مثبتة قبل اجتياز اختبارات الأجهزة ومجموعة البيانات المرجعية. راجع [تدقيق التنفيذ المحلي وخريطة الاستكمال](docs/local-only-implementation-audit-ar.md).

## بنية Android الحالية

- Kotlin وJetpack Compose وRoom وDataStore وWorkManager.
- PDF: PdfBox-Android وPdfRenderer لاستخراج النص الرقمي وتصوير الصفحات محليًا.
- تحسين الصور: ImageEnhancer.
- OCR الإنتاجي الحالي: Tesseract4Android محليًا. محرك ONNX التجريبي غير مفعّل في مسار المعالجة حتى يكتمل تكامل الكشف والقص والتعرّف وترتيب العربية.
- تحليل مناطق الصفحة ومعالجة عربية لاحقة والتحقق من الثقة.
- تحرير وتصدير محلي إلى PDF وDOCX وHTML وMarkdown وJSON.
- حفظ المشاريع والصفحات ونقاط الاستئناف محليًا.

## ما لا ينبغي اعتباره مكتملًا بعد

- محرك ONNX الحالي لا يثبت وحده تكامل كشف النصوص والتخطيط والجداول الكامل الخاص بـPaddleOCR/PP-Structure؛ يجب تدقيق كل نموذج وربطه فعليًا بمسار الاستدلال.
- إعادة الصياغة الذكية المحلية غير متاحة حاليًا؛ يجب أن تبقى معطلة بوضوح بدل توليد نصوص وهمية.
- دقة OCR العربية، واستقرار 100–200 صفحة، واستهلاك الذاكرة والحرارة والبطارية تحتاج قياسًا واختبارات فعلية.
- ما زالت توجد ملفات وعقود Backend قديمة في المستودع، ويجب إزالتها بعد تدقيق جميع مراجعها ومساراتها، لا بمجرد إخفاء إعداداتها.

## النماذج والاتصال

- تُخزن ملفات النماذج داخل مساحة التطبيق الخاصة.
- يمكن استيراد النماذج محليًا، ويمكن أن يتطلب تنزيلها الاختياري اتصال HTTPS مرة واحدة.
- بعد تثبيت النماذج المناسبة، يجب أن تعمل معالجة PDF/OCR/التحرير/التصدير دون إنترنت.
- لا يجوز أن تتحول أي مرحلة معالجة تلقائيًا إلى Backend عند غياب نموذج محلي.

## المستندات الطويلة

يحتوي التطبيق على WorkManager وحفظ صفحات/نقاط تحقق في Room، لكن لا نعلن ضمان دعم 100–200 صفحة قبل اختبار الاستئناف بعد قتل العملية وإعادة تشغيل الجهاز، وقياس الذاكرة والحرارة والبطارية على أجهزة فعلية.

## الاختبارات

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

تظل اختبارات Backend الموجودة منفصلة عن مسار تشغيل Android المحلي، ولا تعتبر نجاحها إثباتًا لاكتمال OCR داخل الهاتف.


## Current migration work

The Android processing worker and ViewModel no longer instantiate or call the legacy backend provider. The worker also no longer creates a network monitor; model downloads remain a separate optional network operation. This is an intermediate cleanup, not a claim that every legacy backend source file or every advanced local AI capability has been removed or completed. See [the verified architecture audit](docs/local-only-implementation-audit-ar.md) for remaining gaps and acceptance criteria.
