package com.example.data.ocr

enum class ModelFamily(val labelAr: String) {
    TESSERACT_BEST("Tesseract (أعلى دقة — tessdata_best)"),
    TESSERACT_FAST("Tesseract (سريع وخفيف — tessdata_fast)"),
    ONNX_LAYOUT("ONNX تحليل التخطيط (PP-DocLayout-S)"),
    ONNX_TABLE("ONNX تحليل الجداول (SLANet_plus)"),
    ONNX_DET("ONNX كشف الأسطر النصية (PP-OCRv5 Det)"),
    ONNX_REC_AR("ONNX التعرّف العربي (PP-OCRv5 Arabic Rec)"),
    ONNX_REC_LATIN("ONNX التعرّف اللاتيني/الفرنسي (PP-OCRv5 Latin Rec)"),
    ONNX_DICT("قاموس أحرف ONNX")
}

data class OnDeviceModelSpec(
    val id: String,
    val family: ModelFamily,
    val titleAr: String,
    val descriptionAr: String,
    val languageCode: String?,
    val relativePath: String,
    val approxSizeMb: Float,
    val minExpectedBytes: Long,
    val downloadUrl: String? = null,
    val expectedSha256: String? = null,
    val fileExtension: String
)

enum class InstalledModelState {
    NOT_INSTALLED,
    DOWNLOADING,
    INSTALLED,
    CORRUPTED
}

data class InstalledModelStatus(
    val spec: OnDeviceModelSpec,
    val state: InstalledModelState,
    val fileSizeBytes: Long = 0L,
    val actualSha256: String? = null,
    val progress: Float = 0f,
    val errorMessage: String? = null
)

/**
 * Catalog of data-only OCR/layout model files stored permanently in app-private storage.
 * No executable code (.so/.dex/.jar/.py) is ever downloaded at runtime (Google Play DCL compliant).
 */
/**
 * Canonical Tesseract language selection shared by readiness checks and initialization.
 * An empty selection intentionally means Arabic, matching the document-processing default.
 */
internal fun normalizeTesseractLanguageCodes(requestedLanguages: List<String>): List<String> =
    requestedLanguages.map { ModelCatalog.tesseractLangCode(it) }.distinct().ifEmpty { listOf("ara") }

object ModelCatalog {

    val tessAraBest = OnDeviceModelSpec(
        id = "tess_ara_best",
        family = ModelFamily.TESSERACT_BEST,
        titleAr = "العربية — دقة عالية (tessdata_best)",
        descriptionAr = "موصى به للنصوص العربية المصوّرة والكتب؛ أبطأ قليلًا من النسخة السريعة لكنه أدق.",
        languageCode = "ara",
        relativePath = "tessdata_best/ara.traineddata",
        approxSizeMb = 4.9f,
        minExpectedBytes = 1_500_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/ara.traineddata",
        fileExtension = "traineddata"
    )

    val tessFraBest = OnDeviceModelSpec(
        id = "tess_fra_best",
        family = ModelFamily.TESSERACT_BEST,
        titleAr = "الفرنسية — دقة عالية (tessdata_best)",
        descriptionAr = "موصى به للمستندات الفرنسية والمختلطة عربية/فرنسية.",
        languageCode = "fra",
        relativePath = "tessdata_best/fra.traineddata",
        approxSizeMb = 3.2f,
        minExpectedBytes = 1_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/fra.traineddata",
        fileExtension = "traineddata"
    )

    val tessEngBest = OnDeviceModelSpec(
        id = "tess_eng_best",
        family = ModelFamily.TESSERACT_BEST,
        titleAr = "الإنجليزية — دقة عالية (tessdata_best)",
        descriptionAr = "موصى به للنصوص الإنجليزية والمصطلحات العلمية.",
        languageCode = "eng",
        relativePath = "tessdata_best/eng.traineddata",
        approxSizeMb = 15.4f,
        minExpectedBytes = 5_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/eng.traineddata",
        fileExtension = "traineddata"
    )

    val tessAraFast = OnDeviceModelSpec(
        id = "tess_ara_fast",
        family = ModelFamily.TESSERACT_FAST,
        titleAr = "العربية — سريع (tessdata_fast)",
        descriptionAr = "نسخة خفيفة وسريعة مناسبة للأجهزة محدودة الموارد أو الفحص الأولي.",
        languageCode = "ara",
        relativePath = "tessdata_fast/ara.traineddata",
        approxSizeMb = 1.4f,
        minExpectedBytes = 500_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/ara.traineddata",
        fileExtension = "traineddata"
    )

    val tessFraFast = OnDeviceModelSpec(
        id = "tess_fra_fast",
        family = ModelFamily.TESSERACT_FAST,
        titleAr = "الفرنسية — سريع (tessdata_fast)",
        descriptionAr = "نسخة خفيفة للفرنسية.",
        languageCode = "fra",
        relativePath = "tessdata_fast/fra.traineddata",
        approxSizeMb = 1.1f,
        minExpectedBytes = 400_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/fra.traineddata",
        fileExtension = "traineddata"
    )

    val tessEngFast = OnDeviceModelSpec(
        id = "tess_eng_fast",
        family = ModelFamily.TESSERACT_FAST,
        titleAr = "الإنجليزية — سريع (tessdata_fast)",
        descriptionAr = "نسخة خفيفة للإنجليزية.",
        languageCode = "eng",
        relativePath = "tessdata_fast/eng.traineddata",
        approxSizeMb = 4.1f,
        minExpectedBytes = 1_500_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata",
        fileExtension = "traineddata"
    )

    // ONNX slots: users import converted official PaddleOCR/PP-Structure ONNX models offline via SAF.
    val onnxDocLayout = OnDeviceModelSpec(
        id = "onnx_pp_doclayout_s",
        family = ModelFamily.ONNX_LAYOUT,
        titleAr = "PP-DocLayout-S (تحليل التخطيط)",
        descriptionAr = "يكشف العناوين والفقرات والجداول والصور والهوامش. استيراد ملف .onnx محليًا.",
        languageCode = null,
        relativePath = "onnx/pp_doclayout_s.onnx",
        approxSizeMb = 4.8f,
        minExpectedBytes = 500_000L,
        downloadUrl = null,
        fileExtension = "onnx"
    )

    val onnxTableSla = OnDeviceModelSpec(
        id = "onnx_slanet_plus",
        family = ModelFamily.ONNX_TABLE,
        titleAr = "SLANet_plus (بنية الجداول)",
        descriptionAr = "يحلل الصفوف والأعمدة والخلايا المدمجة داخل الجداول. استيراد ملف .onnx محليًا.",
        languageCode = null,
        relativePath = "onnx/slanet_plus.onnx",
        approxSizeMb = 7.2f,
        minExpectedBytes = 500_000L,
        downloadUrl = null,
        fileExtension = "onnx"
    )

    val onnxDet = OnDeviceModelSpec(
        id = "onnx_ppocrv5_det",
        family = ModelFamily.ONNX_DET,
        titleAr = "PP-OCRv5 Mobile Det (كشف الأسطر)",
        descriptionAr = "يكشف مواضع الأسطر النصية قبل التعرّف. استيراد ملف .onnx محليًا.",
        languageCode = null,
        relativePath = "onnx/ppocrv5_mobile_det.onnx",
        approxSizeMb = 4.7f,
        minExpectedBytes = 500_000L,
        downloadUrl = null,
        fileExtension = "onnx"
    )

    val onnxRecArabic = OnDeviceModelSpec(
        id = "onnx_ppocrv5_ar_rec",
        family = ModelFamily.ONNX_REC_AR,
        titleAr = "arabic_PP-OCRv5_mobile_rec (تعرّف عربي)",
        descriptionAr = "محرك التعرّف العربي الرئيسي للمقارنة والتحقق مع Tesseract. استيراد ملف .onnx محليًا.",
        languageCode = "ar",
        relativePath = "onnx/arabic_ppocrv5_mobile_rec.onnx",
        approxSizeMb = 16.5f,
        minExpectedBytes = 500_000L,
        downloadUrl = null,
        fileExtension = "onnx"
    )

    val onnxDictArabic = OnDeviceModelSpec(
        id = "onnx_ppocrv5_ar_dict",
        family = ModelFamily.ONNX_DICT,
        titleAr = "قاموس أحرف العربية (arabic_dict.txt)",
        descriptionAr = "مطلوب لفك تشفير CTC لنموذج arabic_PP-OCRv5_mobile_rec. استيراد ملف .txt محليًا.",
        languageCode = "ar",
        relativePath = "onnx/arabic_dict.txt",
        approxSizeMb = 0.05f,
        minExpectedBytes = 100L,
        downloadUrl = null,
        fileExtension = "txt"
    )

    val onnxRecLatin = OnDeviceModelSpec(
        id = "onnx_ppocrv5_latin_rec",
        family = ModelFamily.ONNX_REC_LATIN,
        titleAr = "latin_PP-OCRv5_mobile_rec (فرنسي/إنجليزي)",
        descriptionAr = "محرك التعرّف اللاتيني للنصوص الفرنسية والإنجليزية المختلطة. استيراد ملف .onnx محليًا.",
        languageCode = "latin",
        relativePath = "onnx/latin_ppocrv5_mobile_rec.onnx",
        approxSizeMb = 15.0f,
        minExpectedBytes = 500_000L,
        downloadUrl = null,
        fileExtension = "onnx"
    )

    val onnxDictLatin = OnDeviceModelSpec(
        id = "onnx_ppocrv5_latin_dict",
        family = ModelFamily.ONNX_DICT,
        titleAr = "قاموس الأحرف اللاتينية (latin_dict.txt)",
        descriptionAr = "مطلوب لفك تشفير CTC لنموذج latin_PP-OCRv5_mobile_rec. استيراد ملف .txt محليًا.",
        languageCode = "latin",
        relativePath = "onnx/latin_dict.txt",
        approxSizeMb = 0.05f,
        minExpectedBytes = 100L,
        downloadUrl = null,
        fileExtension = "txt"
    )

    val allModels: List<OnDeviceModelSpec> = listOf(
        tessAraBest,
        tessFraBest,
        tessEngBest,
        tessAraFast,
        tessFraFast,
        tessEngFast,
        onnxDet,
        onnxRecArabic,
        onnxDictArabic,
        onnxRecLatin,
        onnxDictLatin,
        onnxDocLayout,
        onnxTableSla
    )

    fun tesseractLangCode(appLanguage: String): String {
        val normalized = appLanguage.trim().lowercase()
            .substringBefore('-')
            .substringBefore('_')
        return when (normalized) {
            "ar", "ara", "arabic" -> "ara"
            "fr", "fra", "french" -> "fra"
            "en", "eng", "english" -> "eng"
            else -> "ara"
        }
    }

    fun byId(id: String): OnDeviceModelSpec? = allModels.firstOrNull { it.id == id }
}
