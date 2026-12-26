package com.example.data.ocr

enum class BenchmarkCondition(val labelAr: String) {
    PRINTED_CLEAN("مطبوع واضح"),
    SCANNED_LOW_CONTRAST("ممسوح منخفض التباين"),
    PHONE_SKEW_SHADOW("صورة هاتف مائلة وبظل"),
    SMALL_TEXT_NOISY("نص صغير مع ضوضاء"),
    MIXED_SCRIPTS("مختلط عربي/فرنسي/إنجليزي")
}

data class ArabicBenchmarkSample(
    val id: String,
    val condition: BenchmarkCondition,
    val groundTruth: String,
    val languages: List<String>,
    val skewDeg: Float = 0f,
    val addShadow: Boolean = false,
    val addNoise: Boolean = false,
    val lowContrast: Boolean = false,
    val fontSizeSp: Float = 16f,
    val isTableCell: Boolean = false
)

data class ModelBenchmarkSummary(
    val engineId: String,
    val engineLabelAr: String,
    val modelSizeBytes: Long,
    val avgCer: Float,
    val avgWer: Float,
    val avgNumericAccuracy: Float,
    val avgMissingWordRatio: Float,
    val avgPageMs: Long,
    val peakHeapDeltaKb: Long,
    val sampleReports: List<OcrBenchmarkReport>,
    val strengthsAr: String,
    val weaknessesAr: String
)

/**
 * Pure-Kotlin Arabic Ground Truth reference suite covering printed, scanned, phone-photo,
 * diacritics, Indic/Western digits, mixed AR/FR/EN, and table-like samples.
 *
 * Used identically by JVM verification tests and the on-device [OnDeviceBenchmarkRunner].
 */
object ArabicBenchmarkSuite {

    val samples: List<ArabicBenchmarkSample> = listOf(
        ArabicBenchmarkSample(
            id = "ar_printed_formal",
            condition = BenchmarkCondition.PRINTED_CLEAN,
            groundTruth = "تُعد جودة التعرف الضوئي على النصوص العربية أساس بناء المستند الرقمي الموثوق.",
            languages = listOf("ar"),
            fontSizeSp = 17f
        ),
        ArabicBenchmarkSample(
            id = "ar_digits_indic_dates",
            condition = BenchmarkCondition.PRINTED_CLEAN,
            groundTruth = "المبلغ المستحق ١٢٥٠٠ دج بتاريخ 2026/12/26 بنسبة 15%.",
            languages = listOf("ar"),
            fontSizeSp = 16f
        ),
        ArabicBenchmarkSample(
            id = "ar_scanned_contrast",
            condition = BenchmarkCondition.SCANNED_LOW_CONTRAST,
            groundTruth = "يُرجى مراجعة الأرقام الواردة في العقد رقم 458-2026 قبل الاعتماد النهائي.",
            languages = listOf("ar"),
            lowContrast = true,
            addNoise = true,
            fontSizeSp = 15f
        ),
        ArabicBenchmarkSample(
            id = "ar_phone_skew_shadow",
            condition = BenchmarkCondition.PHONE_SKEW_SHADOW,
            groundTruth = "وثيقة إدارية مصورة بالهاتف تحتوي على بيان الميزانية بقيمة 84250 دينار.",
            languages = listOf("ar"),
            skewDeg = 3.2f,
            addShadow = true,
            fontSizeSp = 15f
        ),
        ArabicBenchmarkSample(
            id = "ar_small_noisy",
            condition = BenchmarkCondition.SMALL_TEXT_NOISY,
            groundTruth = "هامش توضيحي صغير: تخضع البيانات للمراجعة المحلية دون اتصال.",
            languages = listOf("ar"),
            addNoise = true,
            fontSizeSp = 11f
        ),
        ArabicBenchmarkSample(
            id = "ar_fr_en_mixed",
            condition = BenchmarkCondition.MIXED_SCRIPTS,
            groundTruth = "تقرير Paper السنوي حول الجودة (résumé officiel) للعام 2026.",
            languages = listOf("ar", "fr", "en"),
            fontSizeSp = 16f
        )
    )
}
