package com.example.data.ocr

enum class ModelFamily(val labelAr: String) {
    ONNX_DET("ONNX كشف الأسطر النصية (PP-OCRv5 Det)"),
    ONNX_REC_AR("ONNX التعرّف العربي (PP-OCRv5 Arabic Rec)"),
    ONNX_REC_LATIN("ONNX التعرّف اللاتيني/الفرنسي (PP-OCRv5 Latin Rec)"),
    ONNX_DICT("قاموس أحرف CTC (PP-OCRv5)"),
    ONNX_ORIENTATION("ONNX تصحيح اتجاه الصفحة (PP-LCNet)"),
    ONNX_TABLE("ONNX تحليل الجداول (SLANet_plus)"),
    ONNX_LAYOUT("ONNX تحليل التخطيط (PP-DocLayoutV4)"),
    TESSERACT_BEST("Tesseract (دقة عالية — tessdata_best)"),
    TESSERACT_FAST("Tesseract (سريع وخفيف — tessdata_fast)")
}

enum class ModelInstallSource(val labelAr: String) {
    NONE("غير مثبّت"),
    DOWNLOADED("تم التنزيل"),
    IMPORTED("مستورد محليًا"),
    PREINSTALLED("مثبّت مسبقًا")
}

enum class InstalledModelState(val labelAr: String) {
    NOT_INSTALLED("غير مثبّت"),
    QUEUED("في قائمة الانتظار"),
    DOWNLOADING("جارٍ التنزيل"),
    PAUSED("متوقف مؤقتًا"),
    VERIFYING("جارٍ التحقق والتثبيت"),
    INSTALLED("مثبّت وجاهز"),
    FAILED("فشل التنزيل"),
    CORRUPTED("ملف تالف")
}

data class ModelPreprocessingConfig(
    val imgMode: String = "BGR",
    val resizeLong: Int? = null,
    val targetHeight: Int? = null,
    val maxWidth: Int? = null,
    val mean: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val std: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val scale: Float = 1f / 255f
)

data class ModelPostprocessingConfig(
    val type: String = "",
    val thresh: Float = 0.30f,
    val boxThresh: Float = 0.60f,
    val maxCandidates: Int = 1000,
    val unclipRatio: Float = 1.5f,
    val reverseArabic: Boolean = false,
    val expectedDictLines: Int? = null
)

data class OnDeviceModelSpec(
    val id: String,
    val family: ModelFamily,
    val name: String = id,
    val titleAr: String,
    val descriptionAr: String,
    val version: String = "1.0.0",
    val languageCode: String?,
    val supportedLanguages: List<String> = listOfNotNull(languageCode),
    val relativePath: String,
    val approxSizeMb: Float,
    val expectedSizeBytes: Long = 0L,
    val minExpectedBytes: Long,
    val downloadUrl: String? = null,
    val configUrl: String? = null,
    val expectedSha256: String? = null,
    val fileExtension: String,
    val requiredDictId: String? = null,
    val requiredRuntimeVersion: String = "1.16.0",
    val inputShape: List<Int> = emptyList(),
    val outputShape: List<Int> = emptyList(),
    val preprocessing: ModelPreprocessingConfig = ModelPreprocessingConfig(),
    val postprocessing: ModelPostprocessingConfig = ModelPostprocessingConfig(),
    val dependencies: List<String> = emptyList(),
    val license: String = "Apache-2.0",
    val sourceRepo: String? = null,
    val optional: Boolean = false
)

data class ModelPackSpec(
    val id: String,
    val titleAr: String,
    val descriptionAr: String,
    val modelIds: List<String>,
    val recommended: Boolean = false,
    val badgeAr: String = ""
)

data class InstalledModelStatus(
    val spec: OnDeviceModelSpec,
    val state: InstalledModelState,
    val source: ModelInstallSource = ModelInstallSource.NONE,
    val installedVersion: String? = null,
    val fileSizeBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val actualSha256: String? = null,
    val progress: Float = 0f,
    val errorMessage: String? = null,
    val isInUse: Boolean = false,
    val hasUpdateAvailable: Boolean = false,
    val verifiedAtMillis: Long = 0L
) {
    val remainingBytes: Long
        get() = if (spec.expectedSizeBytes > 0L) {
            (spec.expectedSizeBytes - downloadedBytes).coerceAtLeast(0L)
        } else {
            0L
        }
}

/**
 * Authoritative catalog of data-only OCR/layout model files stored permanently in app-private storage.
 * All official download URLs point to verified PaddlePaddle HuggingFace / GitHub repositories
 * under Apache-2.0 with exact byte sizes and SHA-256 digests.
 *
 * Strictly zero executable code (.so/.dex/.jar/.py) is ever downloaded at runtime
 * (Google Play DCL compliant).
 */
object ModelCatalog {

    const val ONNX_RUNTIME_VERSION = "1.32.0"

    val onnxDet = OnDeviceModelSpec(
        id = "onnx_ppocrv5_det",
        family = ModelFamily.ONNX_DET,
        name = "PP-OCRv5 Mobile Det",
        titleAr = "كشف الأسطر — PP-OCRv5 Mobile Det",
        descriptionAr = "يكتشف مواضع الأسطر والمناطق النصية داخل صفحات PDF والصور بدقة عالية.",
        version = "5.0.0",
        languageCode = null,
        supportedLanguages = listOf("ar", "fr", "en", "mul"),
        relativePath = "detection/ppocrv5_mobile_det.onnx",
        approxSizeMb = 4.6f,
        expectedSizeBytes = 4_826_518L,
        minExpectedBytes = 4_800_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/main/inference.yml",
        expectedSha256 = "a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d",
        fileExtension = "onnx",
        requiredRuntimeVersion = "1.16.0",
        inputShape = listOf(1, 3, -1, -1),
        outputShape = listOf(1, 1, -1, -1),
        preprocessing = ModelPreprocessingConfig(
            imgMode = "BGR",
            resizeLong = 960,
            mean = listOf(0.485f, 0.456f, 0.406f),
            std = listOf(0.229f, 0.224f, 0.225f)
        ),
        postprocessing = ModelPostprocessingConfig(
            type = "DBPostProcess",
            thresh = 0.30f,
            boxThresh = 0.60f,
            maxCandidates = 1000,
            unclipRatio = 1.5f
        ),
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx"
    )

    val onnxRecArabic = OnDeviceModelSpec(
        id = "onnx_ppocrv5_ar_rec",
        family = ModelFamily.ONNX_REC_AR,
        name = "arabic_PP-OCRv5_mobile_rec",
        titleAr = "التعرّف العربي — arabic_PP-OCRv5_mobile_rec",
        descriptionAr = "محرك التعرّف الرئيسي على النصوص العربية مع دعم الأرقام والترقيم والنصوص المختلطة.",
        version = "5.0.0",
        languageCode = "ar",
        supportedLanguages = listOf("ar", "en"),
        relativePath = "recognition/arabic/arabic_PP-OCRv5_mobile_rec.onnx",
        approxSizeMb = 7.6f,
        expectedSizeBytes = 7_998_947L,
        minExpectedBytes = 7_900_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml",
        expectedSha256 = "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
        fileExtension = "onnx",
        requiredDictId = "onnx_ppocrv5_ar_dict",
        requiredRuntimeVersion = "1.16.0",
        inputShape = listOf(1, 3, 48, -1),
        outputShape = listOf(1, -1, 749),
        preprocessing = ModelPreprocessingConfig(
            imgMode = "BGR",
            targetHeight = 48,
            maxWidth = 1280,
            mean = listOf(0.5f, 0.5f, 0.5f),
            std = listOf(0.5f, 0.5f, 0.5f)
        ),
        postprocessing = ModelPostprocessingConfig(
            type = "CTCLabelDecode",
            reverseArabic = true,
            expectedDictLines = 747
        ),
        dependencies = listOf("onnx_ppocrv5_det", "onnx_ppocrv5_ar_dict"),
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx"
    )

    val onnxDictArabic = OnDeviceModelSpec(
        id = "onnx_ppocrv5_ar_dict",
        family = ModelFamily.ONNX_DICT,
        name = "arabic_dict.txt",
        titleAr = "قاموس الأحرف العربية — arabic_dict.txt",
        descriptionAr = "مطلوب لفك تشفير مخرجات CTC لنموذج arabic_PP-OCRv5_mobile_rec (747 حرفًا).",
        version = "5.0.0",
        languageCode = "ar",
        supportedLanguages = listOf("ar"),
        relativePath = "recognition/arabic/arabic_dict.txt",
        approxSizeMb = 0.01f,
        expectedSizeBytes = 2_369L,
        minExpectedBytes = 1_500L,
        downloadUrl = "https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/dict/ppocrv5_arabic_dict.txt",
        expectedSha256 = "7f92f7dbb9b75a4787a83bfb4f6d14a8ab515525130c9d40a9036f61cf6999e9",
        fileExtension = "txt",
        postprocessing = ModelPostprocessingConfig(expectedDictLines = 747),
        license = "Apache-2.0",
        sourceRepo = "https://github.com/PaddlePaddle/PaddleOCR"
    )

    val onnxRecLatin = OnDeviceModelSpec(
        id = "onnx_ppocrv5_latin_rec",
        family = ModelFamily.ONNX_REC_LATIN,
        name = "latin_PP-OCRv5_mobile_rec",
        titleAr = "التعرّف الفرنسي/الإنجليزي — latin_PP-OCRv5_mobile_rec",
        descriptionAr = "محرك التعرّف على النصوص الفرنسية والإنجليزية واللاتينية والمستندات المختلطة.",
        version = "5.0.0",
        languageCode = "latin",
        supportedLanguages = listOf("fr", "en"),
        relativePath = "recognition/latin/latin_PP-OCRv5_mobile_rec.onnx",
        approxSizeMb = 7.7f,
        expectedSizeBytes = 8_042_023L,
        minExpectedBytes = 7_900_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml",
        expectedSha256 = "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
        fileExtension = "onnx",
        requiredDictId = "onnx_ppocrv5_latin_dict",
        requiredRuntimeVersion = "1.16.0",
        inputShape = listOf(1, 3, 48, -1),
        outputShape = listOf(1, -1, 838),
        preprocessing = ModelPreprocessingConfig(
            imgMode = "BGR",
            targetHeight = 48,
            maxWidth = 1280,
            mean = listOf(0.5f, 0.5f, 0.5f),
            std = listOf(0.5f, 0.5f, 0.5f)
        ),
        postprocessing = ModelPostprocessingConfig(
            type = "CTCLabelDecode",
            reverseArabic = false,
            expectedDictLines = 836
        ),
        dependencies = listOf("onnx_ppocrv5_det", "onnx_ppocrv5_latin_dict"),
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
    )

    val onnxDictLatin = OnDeviceModelSpec(
        id = "onnx_ppocrv5_latin_dict",
        family = ModelFamily.ONNX_DICT,
        name = "latin_dict.txt",
        titleAr = "قاموس الأحرف اللاتينية — latin_dict.txt",
        descriptionAr = "مطلوب لفك تشفير مخرجات CTC لنموذج latin_PP-OCRv5_mobile_rec (836 حرفًا).",
        version = "5.0.0",
        languageCode = "latin",
        supportedLanguages = listOf("fr", "en"),
        relativePath = "recognition/latin/latin_dict.txt",
        approxSizeMb = 0.01f,
        expectedSizeBytes = 2_616L,
        minExpectedBytes = 1_500L,
        downloadUrl = "https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/dict/ppocrv5_latin_dict.txt",
        expectedSha256 = "ccbcc45730b3fbbd9050c5bc74db6a99067141ef1035e3d14889a84a6b9b1aff",
        fileExtension = "txt",
        postprocessing = ModelPostprocessingConfig(expectedDictLines = 836),
        license = "Apache-2.0",
        sourceRepo = "https://github.com/PaddlePaddle/PaddleOCR"
    )

    val onnxDocOrientation = OnDeviceModelSpec(
        id = "onnx_pp_lcnet_doc_ori",
        family = ModelFamily.ONNX_ORIENTATION,
        name = "PP-LCNet_x1_0_doc_ori",
        titleAr = "تصحيح اتجاه الصفحة — PP-LCNet Doc Ori",
        descriptionAr = "مكوّن اختياري لاكتشاف دوران الصفحة (0° / 90° / 180° / 270°) وتصحيحه تلقائيًا.",
        version = "1.0.0",
        languageCode = null,
        supportedLanguages = listOf("mul"),
        relativePath = "orientation/pp_lcnet_doc_ori.onnx",
        approxSizeMb = 6.5f,
        expectedSizeBytes = 6_788_069L,
        minExpectedBytes = 6_500_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx/resolve/main/inference.yml",
        expectedSha256 = "af9a0a4f317ff0709ce752067807f819cb15d883f8ecad89f28df1c6ee2d9c92",
        fileExtension = "onnx",
        inputShape = listOf(1, 3, 224, 224),
        outputShape = listOf(1, 4),
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/PP-LCNet_x1_0_doc_ori_onnx",
        optional = true
    )

    val onnxTableSla = OnDeviceModelSpec(
        id = "onnx_slanet_plus",
        family = ModelFamily.ONNX_TABLE,
        name = "SLANet_plus",
        titleAr = "تحليل بنية الجداول — SLANet_plus",
        descriptionAr = "مكوّن اختياري لتحليل الصفوف والأعمدة والخلايا المدمجة داخل الجداول.",
        version = "1.0.0",
        languageCode = null,
        supportedLanguages = listOf("mul"),
        relativePath = "table/slanet_plus.onnx",
        approxSizeMb = 7.4f,
        expectedSizeBytes = 7_782_138L,
        minExpectedBytes = 7_500_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/SLANet_plus_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/SLANet_plus_onnx/resolve/main/inference.yml",
        expectedSha256 = "7790c0c13ce064782c9d22ebeb16b4da8216f83d3ba576da962c106ef58386da",
        fileExtension = "onnx",
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/SLANet_plus_onnx",
        optional = true
    )

    val onnxDocLayout = OnDeviceModelSpec(
        id = "onnx_pp_doclayout_v4",
        family = ModelFamily.ONNX_LAYOUT,
        name = "PP-DocLayoutV4",
        titleAr = "تحليل التخطيط المتقدّم — PP-DocLayoutV4",
        descriptionAr = "مكوّن اختياري كبير الحجم (~130 MB) لكشف العناوين والفقرات والجداول والصور والهوامش.",
        version = "4.0.0",
        languageCode = null,
        supportedLanguages = listOf("mul"),
        relativePath = "layout/pp_doclayout_v4.onnx",
        approxSizeMb = 130.5f,
        expectedSizeBytes = 136_832_715L,
        minExpectedBytes = 135_000_000L,
        downloadUrl = "https://huggingface.co/PaddlePaddle/PP-DocLayoutV4_onnx/resolve/main/inference.onnx",
        configUrl = "https://huggingface.co/PaddlePaddle/PP-DocLayoutV4_onnx/resolve/main/inference.yml",
        expectedSha256 = "47e158c877ba082674a00463e01a52aa84917f3ba5a2c77731688c85eb4b6e75",
        fileExtension = "onnx",
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/PaddlePaddle/PP-DocLayoutV4_onnx",
        optional = true
    )

    val tessAraBest = OnDeviceModelSpec(
        id = "tess_ara_best",
        family = ModelFamily.TESSERACT_BEST,
        name = "ara.traineddata (best)",
        titleAr = "Tesseract العربية — دقة عالية",
        descriptionAr = "محرك ثانوي للتحقق المزدوج ومقارنة النتائج مع PP-OCRv5.",
        version = "4.1.0",
        languageCode = "ara",
        supportedLanguages = listOf("ar"),
        relativePath = "tesseract/best/ara.traineddata",
        approxSizeMb = 12.0f,
        expectedSizeBytes = 12_603_724L,
        minExpectedBytes = 12_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/ara.traineddata",
        expectedSha256 = "ab9d157d8e38ca00e7e39c7d5363a5239e053f5b0dbdb3167dde9d8124335896",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_best",
        optional = true
    )

    val tessFraBest = OnDeviceModelSpec(
        id = "tess_fra_best",
        family = ModelFamily.TESSERACT_BEST,
        name = "fra.traineddata (best)",
        titleAr = "Tesseract الفرنسية — دقة عالية",
        descriptionAr = "محرك ثانوي للتحقق المزدوج من المستندات الفرنسية والمختلطة.",
        version = "4.1.0",
        languageCode = "fra",
        supportedLanguages = listOf("fr"),
        relativePath = "tesseract/best/fra.traineddata",
        approxSizeMb = 3.8f,
        expectedSizeBytes = 3_972_885L,
        minExpectedBytes = 3_800_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/fra.traineddata",
        expectedSha256 = "907743d98915c91a3906dfbf6e48b97598346698fe53aaa797e1a064ffcac913",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_best",
        optional = true
    )

    val tessEngBest = OnDeviceModelSpec(
        id = "tess_eng_best",
        family = ModelFamily.TESSERACT_BEST,
        name = "eng.traineddata (best)",
        titleAr = "Tesseract الإنجليزية — دقة عالية",
        descriptionAr = "محرك ثانوي للتحقق المزدوج من النصوص الإنجليزية والمصطلحات العلمية.",
        version = "4.1.0",
        languageCode = "eng",
        supportedLanguages = listOf("en"),
        relativePath = "tesseract/best/eng.traineddata",
        approxSizeMb = 14.7f,
        expectedSizeBytes = 15_400_601L,
        minExpectedBytes = 15_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_best/raw/main/eng.traineddata",
        expectedSha256 = "8280aed0782fe27257a68ea10fe7ef324ca0f8d85bd2fd145d1c2b560bcb66ba",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_best",
        optional = true
    )

    val tessAraFast = OnDeviceModelSpec(
        id = "tess_ara_fast",
        family = ModelFamily.TESSERACT_FAST,
        name = "ara.traineddata (fast)",
        titleAr = "Tesseract العربية — سريع",
        descriptionAr = "نسخة خفيفة وسريعة للتحقق أو للأجهزة محدودة الموارد.",
        version = "4.1.0",
        languageCode = "ara",
        supportedLanguages = listOf("ar"),
        relativePath = "tesseract/fast/ara.traineddata",
        approxSizeMb = 1.4f,
        expectedSizeBytes = 1_432_056L,
        minExpectedBytes = 1_300_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/ara.traineddata",
        expectedSha256 = "e3206d3dc87fd50c24a0fb9f01838615911d25168f4e64415244b67d2bb3e729",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_fast",
        optional = true
    )

    val tessFraFast = OnDeviceModelSpec(
        id = "tess_fra_fast",
        family = ModelFamily.TESSERACT_FAST,
        name = "fra.traineddata (fast)",
        titleAr = "Tesseract الفرنسية — سريع",
        descriptionAr = "نسخة خفيفة للفرنسية.",
        version = "4.1.0",
        languageCode = "fra",
        supportedLanguages = listOf("fr"),
        relativePath = "tesseract/fast/fra.traineddata",
        approxSizeMb = 1.1f,
        expectedSizeBytes = 1_130_365L,
        minExpectedBytes = 1_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/fra.traineddata",
        expectedSha256 = "ced037562e8c80c13122dece28dd477d399af80911a28791a66a63ac1e3445ca",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_fast",
        optional = true
    )

    val tessEngFast = OnDeviceModelSpec(
        id = "tess_eng_fast",
        family = ModelFamily.TESSERACT_FAST,
        name = "eng.traineddata (fast)",
        titleAr = "Tesseract الإنجليزية — سريع",
        descriptionAr = "نسخة خفيفة للإنجليزية.",
        version = "4.1.0",
        languageCode = "eng",
        supportedLanguages = listOf("en"),
        relativePath = "tesseract/fast/eng.traineddata",
        approxSizeMb = 3.9f,
        expectedSizeBytes = 4_113_088L,
        minExpectedBytes = 4_000_000L,
        downloadUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata",
        expectedSha256 = "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
        fileExtension = "traineddata",
        license = "Apache-2.0",
        sourceRepo = "https://github.com/tesseract-ocr/tessdata_fast",
        optional = true
    )

    /** The 5 core PP-OCRv5 models requested for primary on-device OCR. */
    val corePpOcrV5Models: List<OnDeviceModelSpec> = listOf(
        onnxDet,
        onnxRecArabic,
        onnxDictArabic,
        onnxRecLatin,
        onnxDictLatin
    )

    /** Dynamic catalog backing — initialized with verified defaults and overrideable from manifest JSON. */
    @Volatile
    private var dynamicModels: List<OnDeviceModelSpec>? = null

    val defaultModels: List<OnDeviceModelSpec> = listOf(
        onnxDet,
        onnxRecArabic,
        onnxDictArabic,
        onnxRecLatin,
        onnxDictLatin,
        onnxDocOrientation,
        onnxTableSla,
        onnxDocLayout,
        tessAraBest,
        tessFraBest,
        tessEngBest,
        tessAraFast,
        tessFraFast,
        tessEngFast
    )

    val allModels: List<OnDeviceModelSpec>
        get() = dynamicModels ?: defaultModels

    fun updateFromManifest(models: List<OnDeviceModelSpec>) {
        if (models.isNotEmpty()) {
            dynamicModels = models
        }
    }

    /** Smart download packs so users only download what they need. */
    val packs: List<ModelPackSpec> = listOf(
        ModelPackSpec(
            id = "pack_ar_ppocrv5",
            titleAr = "حزمة OCR العربية (PP-OCRv5)",
            descriptionAr = "تتضمن كشف الأسطر المشترك + التعرّف العربي + قاموس الأحرف العربي الرسمي.",
            modelIds = listOf(onnxDet.id, onnxRecArabic.id, onnxDictArabic.id),
            recommended = true,
            badgeAr = "موصى به"
        ),
        ModelPackSpec(
            id = "pack_latin_ppocrv5",
            titleAr = "حزمة OCR الفرنسية والإنجليزية (PP-OCRv5)",
            descriptionAr = "تتضمن كشف الأسطر المشترك + التعرّف اللاتيني + قاموس الأحرف اللاتيني.",
            modelIds = listOf(onnxDet.id, onnxRecLatin.id, onnxDictLatin.id),
            recommended = false,
            badgeAr = "متعدد اللغات"
        ),
        ModelPackSpec(
            id = "pack_tess_verify",
            titleAr = "حزمة التحقق المزدوج (Tesseract السريع)",
            descriptionAr = "ملفات عربية وفرنسية وإنجليزية خفيفة للمقارنة والتحقق من المناطق منخفضة الثقة.",
            modelIds = listOf(tessAraFast.id, tessFraFast.id, tessEngFast.id),
            recommended = false,
            badgeAr = "تحقق مزدوج"
        ),
        ModelPackSpec(
            id = "pack_advanced_structure",
            titleAr = "حزمة تحليل الاتجاه والجداول (اختيارية)",
            descriptionAr = "تتضمن تصحيح اتجاه الصفحة (PP-LCNet) وتحليل الجداول (SLANet_plus).",
            modelIds = listOf(onnxDocOrientation.id, onnxTableSla.id),
            recommended = false,
            badgeAr = "متقدم"
        )
    )

    /** Expands a model spec with any required paired dependencies (e.g. Arabic Rec -> Arabic Dict). */
    fun resolveWithDependencies(spec: OnDeviceModelSpec): List<OnDeviceModelSpec> {
        val result = LinkedHashMap<String, OnDeviceModelSpec>()
        fun visit(item: OnDeviceModelSpec) {
            for (depId in item.dependencies) {
                val dep = byId(depId) ?: continue
                if (!result.containsKey(dep.id)) visit(dep)
            }
            item.requiredDictId?.let { dictId ->
                val dict = byId(dictId)
                if (dict != null && !result.containsKey(dict.id)) visit(dict)
            }
            result[item.id] = item
        }
        visit(spec)
        return result.values.toList()
    }

    /** Old legacy relative paths used prior to the unified storage refactor (for zero-data-loss migration). */
    fun legacyRelativePathFor(modelId: String): String? = when (modelId) {
        onnxDet.id -> "onnx/ppocrv5_mobile_det.onnx"
        onnxRecArabic.id -> "onnx/arabic_ppocrv5_mobile_rec.onnx"
        onnxDictArabic.id -> "onnx/arabic_dict.txt"
        onnxRecLatin.id -> "onnx/latin_ppocrv5_mobile_rec.onnx"
        onnxDictLatin.id -> "onnx/latin_dict.txt"
        onnxTableSla.id -> "onnx/slanet_plus.onnx"
        tessAraBest.id -> "tessdata_best/ara.traineddata"
        tessFraBest.id -> "tessdata_best/fra.traineddata"
        tessEngBest.id -> "tessdata_best/eng.traineddata"
        tessAraFast.id -> "tessdata_fast/ara.traineddata"
        tessFraFast.id -> "tessdata_fast/fra.traineddata"
        tessEngFast.id -> "tessdata_fast/eng.traineddata"
        else -> null
    }

    fun tesseractLangCode(appLanguage: String): String = when (appLanguage.lowercase()) {
        "ar", "ara" -> "ara"
        "fr", "fra" -> "fra"
        "en", "eng" -> "eng"
        else -> "ara"
    }

    fun byId(id: String): OnDeviceModelSpec? = allModels.firstOrNull { it.id == id }
        ?: defaultModels.firstOrNull { it.id == id }
}
