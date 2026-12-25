package com.example.core.i18n

import com.example.domain.model.AppLanguage
import com.example.domain.model.BlockType
import com.example.domain.model.ExportFormat
import com.example.domain.model.PageType
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.RewriteMode
import com.example.domain.model.StageId

data class AppStrings(
    val appName: String,
    val tagline: String,
    val navHome: String,
    val navProjects: String,
    val navTemplates: String,
    val navSettings: String,
    val heroTitle: String,
    val heroSubtitle: String,
    val importPdf: String,
    val importImages: String,
    val trySampleArabic: String,
    val recentDocuments: String,
    val activeProcessing: String,
    val noProjectsTitle: String,
    val noProjectsBody: String,
    val statProjects: String,
    val statPages: String,
    val statBlocks: String,
    val statAvgQuality: String,
    val importConfigTitle: String,
    val fileInfo: String,
    val fileSize: String,
    val pageCount: String,
    val languagesLabel: String,
    val reconstructionModeLabel: String,
    val templateLabel: String,
    val enhancementLabel: String,
    val startProcessing: String,
    val autoContrast: String,
    val removeShadows: String,
    val sharpenText: String,
    val grayscaleMode: String,
    val preserveDiacritics: String,
    val pipelineTitle: String,
    val retryStage: String,
    val openEditor: String,
    val openCompare: String,
    val beforeAfterTitle: String,
    val beforeLabel: String,
    val afterLabel: String,
    val editorTitle: String,
    val inspector: String,
    val pages: String,
    val addBlock: String,
    val searchReplace: String,
    val versions: String,
    val export: String,
    val compare: String,
    val aiRewrite: String,
    val undo: String,
    val redo: String,
    val saveSnapshot: String,
    val restoreVersion: String,
    val searchHint: String,
    val replaceHint: String,
    val replaceAll: String,
    val resetOriginal: String,
    val markVerified: String,
    val confidence: String,
    val direction: String,
    val fontSize: String,
    val addRow: String,
    val addCol: String,
    val removeRow: String,
    val removeCol: String,
    val aiNoticeTitle: String,
    val aiNoticeBody: String,
    val generateSuggestion: String,
    val acceptChange: String,
    val rejectChange: String,
    val originalTextLabel: String,
    val suggestedTextLabel: String,
    val protectedTermsHint: String,
    val audienceLabel: String,
    val formalityLabel: String,
    val sensitiveSafe: String,
    val sensitiveWarning: String,
    val exportTitle: String,
    val exportFormatLabel: String,
    val pageSizeLabel: String,
    val qualityLabel: String,
    val headersFooters: String,
    val pageNumbers: String,
    val includeImages: String,
    val exportNow: String,
    val shareFile: String,
    val saveToDevice: String,
    val exportReady: String,
    val compareTitle: String,
    val modeSideBySide: String,
    val modeDiff: String,
    val originalPage: String,
    val enhancedPage: String,
    val reconstructedPage: String,
    val settingsTitle: String,
    val appLanguageLabel: String,
    val themeLabel: String,
    val themeSystem: String,
    val themeLight: String,
    val themeDark: String,
    val techAuditTitle: String,
    val privacyTitle: String,
    val privacyBody: String,
    val rename: String,
    val duplicate: String,
    val delete: String,
    val cancel: String,
    val confirm: String,
    val savedLabel: String,
    val issuesLabel: String,
    val language: AppLanguage
) {
    fun stageName(stage: StageId): String = when (language) {
        AppLanguage.AR -> when (stage) {
            StageId.INGEST -> "رفع وفحص الملف الأصلي"
            StageId.ANALYZE_PAGES -> "تحليل وتصنيف الصفحات"
            StageId.ENHANCE_IMAGES -> "تحسين جودة الصور وإزالة الظلال"
            StageId.OCR_LAYOUT -> "التعرف الضوئي OCR وتحليل التخطيط"
            StageId.RECONSTRUCT -> "إعادة بناء المستند الرقمي والجداول"
            StageId.QUALITY_CHECK -> "مراجعة الجودة وحماية المعلومات"
            StageId.PREPARE_EDITOR -> "حفظ المشروع وتجهيز المحرر"
        }
        AppLanguage.FR -> when (stage) {
            StageId.INGEST -> "Import et vérification PDF"
            StageId.ANALYZE_PAGES -> "Analyse des pages"
            StageId.ENHANCE_IMAGES -> "Amélioration des images"
            StageId.OCR_LAYOUT -> "OCR et analyse de mise en page"
            StageId.RECONSTRUCT -> "Reconstruction du document"
            StageId.QUALITY_CHECK -> "Contrôle qualité & données"
            StageId.PREPARE_EDITOR -> "Préparation de l'éditeur"
        }
        AppLanguage.EN -> when (stage) {
            StageId.INGEST -> "Ingest & integrity check"
            StageId.ANALYZE_PAGES -> "Page classification"
            StageId.ENHANCE_IMAGES -> "Image enhancement"
            StageId.OCR_LAYOUT -> "OCR & layout analysis"
            StageId.RECONSTRUCT -> "Document & table reconstruction"
            StageId.QUALITY_CHECK -> "Quality & sensitive data check"
            StageId.PREPARE_EDITOR -> "Save & prepare editor"
        }
    }

    fun reconstructionName(mode: ReconstructionMode): String = when (language) {
        AppLanguage.AR -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "إعادة التصميم الكاملة"
            ReconstructionMode.PRESERVE_ORIGINAL -> "المحافظة على التصميم الأصلي"
            ReconstructionMode.HYBRID_MODERN -> "التصميم الهجين"
        }
        AppLanguage.FR -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "Refonte complète"
            ReconstructionMode.PRESERVE_ORIGINAL -> "Conserver l'original"
            ReconstructionMode.HYBRID_MODERN -> "Design hybride"
        }
        AppLanguage.EN -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "Full Redesign"
            ReconstructionMode.PRESERVE_ORIGINAL -> "Preserve Original"
            ReconstructionMode.HYBRID_MODERN -> "Hybrid Modern"
        }
    }

    fun reconstructionDesc(mode: ReconstructionMode): String = when (language) {
        AppLanguage.AR -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "تنظيم جديد بالكامل بقالب حديث مع الحفاظ التام على المحتوى والمعلومات"
            ReconstructionMode.PRESERVE_ORIGINAL -> "إبقاء توزيع العناصر قريباً من الأصل مع تحويل النصوص لعناصر رقمية"
            ReconstructionMode.HYBRID_MODERN -> "احترام الهوية العامة مع تطوير الخطوط والجداول والمسافات والألوان"
        }
        AppLanguage.FR -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "Nouvelle mise en page moderne en conservant tout le contenu"
            ReconstructionMode.PRESERVE_ORIGINAL -> "Structure proche de l'original avec texte numérique éditable"
            ReconstructionMode.HYBRID_MODERN -> "Équilibre entre identité d'origine et typographie moderne"
        }
        AppLanguage.EN -> when (mode) {
            ReconstructionMode.FULL_REDESIGN -> "Fresh editorial layout keeping all original facts intact"
            ReconstructionMode.PRESERVE_ORIGINAL -> "Keeps page layout close to source with digital editable blocks"
            ReconstructionMode.HYBRID_MODERN -> "Preserves structure while upgrading fonts, tables, and spacing"
        }
    }

    fun blockTypeName(type: BlockType): String = when (language) {
        AppLanguage.AR -> when (type) {
            BlockType.HEADING_1 -> "عنوان رئيسي"
            BlockType.HEADING_2 -> "عنوان فرعي"
            BlockType.HEADING_3 -> "عنوان ثالث"
            BlockType.PARAGRAPH -> "فقرة نصية"
            BlockType.BULLET_LIST -> "قائمة نقطية"
            BlockType.NUMBERED_LIST -> "قائمة رقمية"
            BlockType.TABLE -> "جدول"
            BlockType.IMAGE -> "صورة"
            BlockType.QUOTE -> "اقتباس"
            BlockType.FOOTNOTE -> "حاشية سفلية"
            BlockType.HEADER -> "رأس الصفحة"
            BlockType.FOOTER -> "تذييل الصفحة"
        }
        AppLanguage.FR -> when (type) {
            BlockType.HEADING_1 -> "Titre 1"
            BlockType.HEADING_2 -> "Titre 2"
            BlockType.HEADING_3 -> "Titre 3"
            BlockType.PARAGRAPH -> "Paragraphe"
            BlockType.BULLET_LIST -> "Liste à puces"
            BlockType.NUMBERED_LIST -> "Liste numérotée"
            BlockType.TABLE -> "Tableau"
            BlockType.IMAGE -> "Image"
            BlockType.QUOTE -> "Citation"
            BlockType.FOOTNOTE -> "Note de bas"
            BlockType.HEADER -> "En-tête"
            BlockType.FOOTER -> "Pied de page"
        }
        AppLanguage.EN -> when (type) {
            BlockType.HEADING_1 -> "Heading 1"
            BlockType.HEADING_2 -> "Heading 2"
            BlockType.HEADING_3 -> "Heading 3"
            BlockType.PARAGRAPH -> "Paragraph"
            BlockType.BULLET_LIST -> "Bullet List"
            BlockType.NUMBERED_LIST -> "Numbered List"
            BlockType.TABLE -> "Table"
            BlockType.IMAGE -> "Image"
            BlockType.QUOTE -> "Quote"
            BlockType.FOOTNOTE -> "Footnote"
            BlockType.HEADER -> "Header"
            BlockType.FOOTER -> "Footer"
        }
    }

    fun pageTypeName(type: PageType): String = when (language) {
        AppLanguage.AR -> when (type) {
            PageType.DIGITAL_TEXT -> "نص رقمي"
            PageType.SCANNED_IMAGE -> "ممسوحة ضوئياً"
            PageType.MIXED -> "نص وصور"
            PageType.TABLE_HEAVY -> "تحتوي جداول"
            PageType.DIAGRAM_CHART -> "مخططات ورسوم"
            PageType.MULTI_COLUMN -> "متعددة الأعمدة"
        }
        AppLanguage.FR -> when (type) {
            PageType.DIGITAL_TEXT -> "Texte numérique"
            PageType.SCANNED_IMAGE -> "Scannée"
            PageType.MIXED -> "Mixte"
            PageType.TABLE_HEAVY -> "Tableaux"
            PageType.DIAGRAM_CHART -> "Graphiques"
            PageType.MULTI_COLUMN -> "Multi-colonnes"
        }
        AppLanguage.EN -> when (type) {
            PageType.DIGITAL_TEXT -> "Digital text"
            PageType.SCANNED_IMAGE -> "Scanned"
            PageType.MIXED -> "Mixed"
            PageType.TABLE_HEAVY -> "Tables"
            PageType.DIAGRAM_CHART -> "Charts"
            PageType.MULTI_COLUMN -> "Multi-column"
        }
    }

    fun rewriteModeName(mode: RewriteMode): String = when (language) {
        AppLanguage.AR -> when (mode) {
            RewriteMode.SPELL_CHECK -> "تصحيح إملائي"
            RewriteMode.GRAMMAR -> "تصحيح نحوي"
            RewriteMode.STYLE_POLISH -> "تحسين الأسلوب"
            RewriteMode.CLARITY -> "زيادة الوضوح"
            RewriteMode.PROFESSIONAL -> "أسلوب احترافي"
            RewriteMode.ACADEMIC -> "أسلوب أكاديمي"
            RewriteMode.OFFICIAL_ADMIN -> "أسلوب إداري"
            RewriteMode.SIMPLIFY -> "تبسيط النص"
            RewriteMode.SHORTEN -> "اختصار"
            RewriteMode.EXPAND -> "توسيع الشرح"
            RewriteMode.REMOVE_REPETITION -> "إزالة التكرار"
            RewriteMode.COHERENCE -> "تحسين الترابط"
            RewriteMode.TONE_SHIFT -> "تغيير النبرة"
        }
        AppLanguage.FR -> when (mode) {
            RewriteMode.SPELL_CHECK -> "Orthographe"
            RewriteMode.GRAMMAR -> "Grammaire"
            RewriteMode.STYLE_POLISH -> "Style"
            RewriteMode.CLARITY -> "Clarté"
            RewriteMode.PROFESSIONAL -> "Professionnel"
            RewriteMode.ACADEMIC -> "Académique"
            RewriteMode.OFFICIAL_ADMIN -> "Administratif"
            RewriteMode.SIMPLIFY -> "Simplifier"
            RewriteMode.SHORTEN -> "Raccourcir"
            RewriteMode.EXPAND -> "Développer"
            RewriteMode.REMOVE_REPETITION -> "Sans répétition"
            RewriteMode.COHERENCE -> "Cohérence"
            RewriteMode.TONE_SHIFT -> "Ton"
        }
        AppLanguage.EN -> when (mode) {
            RewriteMode.SPELL_CHECK -> "Spelling"
            RewriteMode.GRAMMAR -> "Grammar"
            RewriteMode.STYLE_POLISH -> "Polish Style"
            RewriteMode.CLARITY -> "Clarity"
            RewriteMode.PROFESSIONAL -> "Professional"
            RewriteMode.ACADEMIC -> "Academic"
            RewriteMode.OFFICIAL_ADMIN -> "Official"
            RewriteMode.SIMPLIFY -> "Simplify"
            RewriteMode.SHORTEN -> "Shorten"
            RewriteMode.EXPAND -> "Expand"
            RewriteMode.REMOVE_REPETITION -> "Remove Repetition"
            RewriteMode.COHERENCE -> "Coherence"
            RewriteMode.TONE_SHIFT -> "Tone Shift"
        }
    }

    fun exportFormatDesc(format: ExportFormat): String = when (language) {
        AppLanguage.AR -> when (format) {
            ExportFormat.PDF -> "PDF رقمي أنيق بتنسيق RTL وجداول مصممة"
            ExportFormat.DOCX -> "ملف Word قابل للتحرير (OOXML RTL)"
            ExportFormat.HTML -> "صفحة HTML معدة للطباعة مع CSS"
            ExportFormat.MARKDOWN -> "ملف Markdown منظم وسهل النسخ"
            ExportFormat.JSON -> "النموذج الداخلي الكامل للمستند JSON"
        }
        AppLanguage.FR -> when (format) {
            ExportFormat.PDF -> "PDF numérique propre avec mise en page RTL"
            ExportFormat.DOCX -> "Document Word éditable (OOXML)"
            ExportFormat.HTML -> "HTML prêt à imprimer avec CSS"
            ExportFormat.MARKDOWN -> "Markdown structuré"
            ExportFormat.JSON -> "Modèle JSON interne complet"
        }
        AppLanguage.EN -> when (format) {
            ExportFormat.PDF -> "Clean digital PDF with RTL & styled tables"
            ExportFormat.DOCX -> "Editable Word file (OOXML RTL)"
            ExportFormat.HTML -> "Print-ready semantic HTML + CSS"
            ExportFormat.MARKDOWN -> "Structured Markdown document"
            ExportFormat.JSON -> "Full internal document JSON schema"
        }
    }
}

fun stringsFor(language: AppLanguage): AppStrings = when (language) {
    AppLanguage.AR -> AppStrings(
        appName = "ورق ستوديو",
        tagline = "منصة إعادة بناء وتحرير ملفات PDF",
        navHome = "الرئيسية",
        navProjects = "المشاريع",
        navTemplates = "القوالب",
        navSettings = "الإعدادات",
        heroTitle = "مكتبة المستندات",
        heroSubtitle = "استيراد ملفات PDF والصور، استخراج النصوص الرقمية محليًا، والتعرف الضوئي وتحليل التخطيط عبر خادم Paper ذاتي الاستضافة.",
        importPdf = "استيراد ملف PDF",
        importImages = "استيراد صور",
        trySampleArabic = "تجربة نموذج عربي",
        recentDocuments = "المستندات الأخيرة",
        activeProcessing = "قيد المعالجة",
        noProjectsTitle = "لا توجد مستندات بعد",
        noProjectsBody = "استورد ملف PDF أو صورًا لبدء مشروع جديد. تُستخرج طبقة النص الرقمي محليًا، ويعالج خادم Paper الذاتي الصفحات المصوّرة والجداول.",
        statProjects = "المشاريع",
        statPages = "الصفحات",
        statBlocks = "العناصر",
        statAvgQuality = "متوسط الثقة",
        importConfigTitle = "إعداد استيراد ومعالجة المستند",
        fileInfo = "معلومات الملف الأصلي",
        fileSize = "الحجم",
        pageCount = "الصفحات",
        languagesLabel = "لغات المستند",
        reconstructionModeLabel = "نمط إعادة البناء",
        templateLabel = "قالب التصميم",
        enhancementLabel = "تحسين الصور قبل التحليل",
        startProcessing = "بدء المعالجة وإعادة البناء",
        autoContrast = "تحسين التباين تلقائياً",
        removeShadows = "إزالة الظلال وتوحيد الخلفية",
        sharpenText = "توضيح الحروف والرموز",
        grayscaleMode = "تحويل إلى تدرج رمادي",
        preserveDiacritics = "حماية التشكيل والنقاط العربية",
        pipelineTitle = "مسار المعالجة وإعادة البناء",
        retryStage = "إعادة تنفيذ المرحلة",
        openEditor = "فتح المحرر",
        openCompare = "مقارنة الأصل بالجديد",
        beforeAfterTitle = "مقارنة تحسين الصفحة",
        beforeLabel = "الأصلية",
        afterLabel = "المحسّنة",
        editorTitle = "محرر المستندات",
        inspector = "الخصائص",
        pages = "الصفحات",
        addBlock = "إضافة عنصر",
        searchReplace = "بحث واستبدال",
        versions = "الإصدارات",
        export = "تصدير",
        compare = "مقارنة",
        aiRewrite = "إعادة الصياغة",
        undo = "تراجع",
        redo = "إعادة",
        saveSnapshot = "حفظ نسخة",
        restoreVersion = "استعادة",
        searchHint = "ابحث داخل المستند...",
        replaceHint = "استبدل بـ...",
        replaceAll = "استبدال الكل",
        resetOriginal = "استعادة النص الأصلي",
        markVerified = "اعتماد كمُراجع",
        confidence = "الثقة",
        direction = "الاتجاه",
        fontSize = "حجم الخط",
        addRow = "إضافة صف",
        addCol = "إضافة عمود",
        removeRow = "حذف صف",
        removeCol = "حذف عمود",
        aiNoticeTitle = "خادم Paper الذاتي غير مضاف",
        aiNoticeBody = "يعمل التطبيق بشكل مستقل عبر خادم Paper ذاتي الاستضافة (PaddleOCR / Tesseract). أضف عنوان الخادم ورمز الوصول في الإعدادات لمعالجة الصفحات المصوّرة والجداول؛ وتُستخرج النصوص الرقمية محليًا مباشرةً.",
        generateSuggestion = "توليد صياغة مقترحة",
        acceptChange = "اعتماد التعديل",
        rejectChange = "رفض",
        originalTextLabel = "النص الأصلي",
        suggestedTextLabel = "الصياغة المقترحة",
        protectedTermsHint = "مصطلحات محمية (مفصولة بفاصلة)",
        audienceLabel = "الجمهور المستهدف",
        formalityLabel = "مستوى الرسمية",
        sensitiveSafe = "الأرقام والتواريخ والمصطلحات المحمية مطابقة للأصل",
        sensitiveWarning = "تحذير: تغيّرت بيانات حساسة أو أرقام/تواريخ",
        exportTitle = "تصدير المستند الرقمي",
        exportFormatLabel = "صيغة التصدير",
        pageSizeLabel = "حجم الصفحة",
        qualityLabel = "جودة الملف",
        headersFooters = "تضمين الرأس والتذييل",
        pageNumbers = "ترقيم الصفحات",
        includeImages = "تضمين الصور",
        exportNow = "إنشاء الملف الآن",
        shareFile = "مشاركة الملف",
        saveToDevice = "حفظ في الجهاز",
        exportReady = "تم إنشاء الملف بنجاح وهو جاهز للمشاركة أو الحفظ",
        compareTitle = "مقارنة المستند الأصلي والجديد",
        modeSideBySide = "عرض جانبي",
        modeDiff = "مقارنة النصوص",
        originalPage = "الأصل",
        enhancedPage = "المحسّنة",
        reconstructedPage = "المُعاد بناؤها",
        settingsTitle = "الإعدادات والشفافية",
        appLanguageLabel = "لغة الواجهة",
        themeLabel = "المظهر",
        themeSystem = "تلقائي",
        themeLight = "فاتح",
        themeDark = "داكن",
        techAuditTitle = "سجل التقنيات والتراخيص",
        privacyTitle = "الخصوصية والأمان المحلي",
        privacyBody = "تُحفظ ملفات PDF الأصلية ومشاريعك وإصداراتك محلياً على جهازك. يُشفَّر رمز الوصول لخادم Paper باستخدام Android Keystore، لكن التشفير المحلي لا يضمن حماية مطلقة على الأجهزة المخترقة أو ذات صلاحيات الروت.",
        rename = "إعادة تسمية",
        duplicate = "نسخ المشروع",
        delete = "حذف",
        cancel = "إلغاء",
        confirm = "تأكيد",
        savedLabel = "تم الحفظ",
        issuesLabel = "ملاحظات جودة",
        language = AppLanguage.AR
    )
    AppLanguage.FR -> AppStrings(
        appName = "Waraq Studio",
        tagline = "Reconstruction & édition PDF intelligente",
        navHome = "Accueil",
        navProjects = "Projets",
        navTemplates = "Modèles",
        navSettings = "Paramètres",
        heroTitle = "Bibliothèque de documents",
        heroSubtitle = "Import PDF et images, extraction numérique locale et OCR auto-hébergé via votre serveur Paper indépendant.",
        importPdf = "Importer un PDF",
        importImages = "Importer images",
        trySampleArabic = "Modèle arabe",
        recentDocuments = "Documents récents",
        activeProcessing = "En cours",
        noProjectsTitle = "Aucun document pour l'instant",
        noProjectsBody = "Importez un PDF ou des images pour créer un projet. Le texte numérique est extrait localement; le serveur Paper auto-hébergé traite les pages scannées et les tableaux.",
        statProjects = "Projets",
        statPages = "Pages",
        statBlocks = "Blocs",
        statAvgQuality = "Confiance",
        importConfigTitle = "Configuration d'import",
        fileInfo = "Informations fichier",
        fileSize = "Taille",
        pageCount = "Pages",
        languagesLabel = "Langues du document",
        reconstructionModeLabel = "Mode de reconstruction",
        templateLabel = "Modèle de design",
        enhancementLabel = "Amélioration d'image",
        startProcessing = "Lancer le traitement",
        autoContrast = "Contraste automatique",
        removeShadows = "Suppression des ombres",
        sharpenText = "Netteté du texte",
        grayscaleMode = "Niveaux de gris",
        preserveDiacritics = "Préserver les diacritiques arabes",
        pipelineTitle = "Pipeline de traitement",
        retryStage = "Relancer l'étape",
        openEditor = "Ouvrir l'éditeur",
        openCompare = "Comparer",
        beforeAfterTitle = "Comparaison d'image",
        beforeLabel = "Originale",
        afterLabel = "Améliorée",
        editorTitle = "Éditeur de document",
        inspector = "Propriétés",
        pages = "Pages",
        addBlock = "Ajouter bloc",
        searchReplace = "Rechercher",
        versions = "Versions",
        export = "Exporter",
        compare = "Comparer",
        aiRewrite = "Reformuler",
        undo = "Annuler",
        redo = "Rétablir",
        saveSnapshot = "Sauver version",
        restoreVersion = "Restaurer",
        searchHint = "Rechercher...",
        replaceHint = "Remplacer par...",
        replaceAll = "Tout remplacer",
        resetOriginal = "Texte d'origine",
        markVerified = "Marquer vérifié",
        confidence = "Confiance",
        direction = "Direction",
        fontSize = "Taille police",
        addRow = "Ajouter ligne",
        addCol = "Ajouter col.",
        removeRow = "Suppr. ligne",
        removeCol = "Suppr. col.",
        aiNoticeTitle = "Serveur Paper auto-hébergé non configuré",
        aiNoticeBody = "L'application fonctionne de manière autonome avec votre serveur Paper auto-hébergé (PaddleOCR / Tesseract). Configurez l'URL et le jeton d'accès dans Paramètres pour l'OCR des pages scannées; le texte numérique est extrait localement.",
        generateSuggestion = "Générer une suggestion",
        acceptChange = "Accepter",
        rejectChange = "Rejeter",
        originalTextLabel = "Original",
        suggestedTextLabel = "Suggestion",
        protectedTermsHint = "Termes protégés (séparés par virgule)",
        audienceLabel = "Public cible",
        formalityLabel = "Formalité",
        sensitiveSafe = "Chiffres, dates et termes protégés préservés",
        sensitiveWarning = "Attention : des données sensibles ont changé",
        exportTitle = "Exporter le document",
        exportFormatLabel = "Format",
        pageSizeLabel = "Format page",
        qualityLabel = "Qualité",
        headersFooters = "En-têtes et pieds de page",
        pageNumbers = "Numéros de page",
        includeImages = "Inclure images",
        exportNow = "Générer maintenant",
        shareFile = "Partager",
        saveToDevice = "Enregistrer",
        exportReady = "Fichier généré et prêt à partager",
        compareTitle = "Comparaison original vs reconstruit",
        modeSideBySide = "Côte à côte",
        modeDiff = "Diff texte",
        originalPage = "Original",
        enhancedPage = "Améliorée",
        reconstructedPage = "Reconstruite",
        settingsTitle = "Paramètres & Audit",
        appLanguageLabel = "Langue de l'interface",
        themeLabel = "Thème",
        themeSystem = "Système",
        themeLight = "Clair",
        themeDark = "Sombre",
        techAuditTitle = "Audit des technologies & licences",
        privacyTitle = "Confidentialité locale",
        privacyBody = "Vos fichiers PDF et projets restent stockés localement. Le jeton d'accès au serveur Paper est chiffré via Android Keystore, sans garantie absolue sur un appareil rooté ou compromis.",
        rename = "Renommer",
        duplicate = "Dupliquer",
        delete = "Supprimer",
        cancel = "Annuler",
        confirm = "Confirmer",
        savedLabel = "Enregistré",
        issuesLabel = "Alertes qualité",
        language = AppLanguage.FR
    )
    AppLanguage.EN -> AppStrings(
        appName = "Waraq Studio",
        tagline = "Intelligent PDF Reconstruction Studio",
        navHome = "Home",
        navProjects = "Projects",
        navTemplates = "Templates",
        navSettings = "Settings",
        heroTitle = "Document Library",
        heroSubtitle = "Import PDFs and images, extract digital text locally, and run self-hosted OCR and layout analysis via your Paper server.",
        importPdf = "Import PDF",
        importImages = "Import Images",
        trySampleArabic = "Arabic sample",
        recentDocuments = "Recent Documents",
        activeProcessing = "Processing",
        noProjectsTitle = "No documents yet",
        noProjectsBody = "Import a PDF or images to start. Digital text layers extract locally; your self-hosted Paper backend processes scanned pages and tables.",
        statProjects = "Projects",
        statPages = "Pages",
        statBlocks = "Blocks",
        statAvgQuality = "Avg Confidence",
        importConfigTitle = "Import & Pipeline Setup",
        fileInfo = "Source File Info",
        fileSize = "Size",
        pageCount = "Pages",
        languagesLabel = "Document Languages",
        reconstructionModeLabel = "Reconstruction Mode",
        templateLabel = "Design Template",
        enhancementLabel = "Pre-OCR Image Enhancement",
        startProcessing = "Start Processing",
        autoContrast = "Auto contrast stretch",
        removeShadows = "Shadow removal & leveling",
        sharpenText = "Sharpen glyphs & ink",
        grayscaleMode = "Grayscale mode",
        preserveDiacritics = "Preserve Arabic dots & marks",
        pipelineTitle = "Processing Pipeline",
        retryStage = "Retry Stage",
        openEditor = "Open Editor",
        openCompare = "Compare Source",
        beforeAfterTitle = "Enhancement Preview",
        beforeLabel = "Original",
        afterLabel = "Enhanced",
        editorTitle = "Document Editor",
        inspector = "Properties",
        pages = "Pages",
        addBlock = "Add Block",
        searchReplace = "Find & Replace",
        versions = "Versions",
        export = "Export",
        compare = "Compare",
        aiRewrite = "AI Rewrite",
        undo = "Undo",
        redo = "Redo",
        saveSnapshot = "Save Version",
        restoreVersion = "Restore",
        searchHint = "Find in document...",
        replaceHint = "Replace with...",
        replaceAll = "Replace All",
        resetOriginal = "Reset to Original",
        markVerified = "Mark Verified",
        confidence = "Confidence",
        direction = "Direction",
        fontSize = "Font Size",
        addRow = "Add Row",
        addCol = "Add Column",
        removeRow = "Remove Row",
        removeCol = "Remove Col",
        aiNoticeTitle = "Self-hosted Paper server not configured",
        aiNoticeBody = "This app runs independently with your self-hosted Paper backend (PaddleOCR / Tesseract). Add the server URL and access token in Settings to process scanned pages and tables; digital text extracts locally.",
        generateSuggestion = "Generate Suggestion",
        acceptChange = "Accept Change",
        rejectChange = "Reject",
        originalTextLabel = "Original",
        suggestedTextLabel = "Suggested",
        protectedTermsHint = "Protected terms (comma separated)",
        audienceLabel = "Target Audience",
        formalityLabel = "Formality",
        sensitiveSafe = "Numbers, dates & protected terms match original",
        sensitiveWarning = "Warning: sensitive numbers, dates, or terms changed",
        exportTitle = "Export Digital Document",
        exportFormatLabel = "Export Format",
        pageSizeLabel = "Page Size",
        qualityLabel = "Quality Preset",
        headersFooters = "Include headers & footers",
        pageNumbers = "Page numbers",
        includeImages = "Include images",
        exportNow = "Generate File",
        shareFile = "Share",
        saveToDevice = "Save to Device",
        exportReady = "File generated and ready to share or save",
        compareTitle = "Original vs. Reconstructed",
        modeSideBySide = "Side by Side",
        modeDiff = "Text Diff",
        originalPage = "Original",
        enhancedPage = "Enhanced",
        reconstructedPage = "Reconstructed",
        settingsTitle = "Settings & Audit",
        appLanguageLabel = "App Language",
        themeLabel = "Theme",
        themeSystem = "System",
        themeLight = "Light",
        themeDark = "Dark",
        techAuditTitle = "Technology & License Audit",
        privacyTitle = "Local-First Privacy",
        privacyBody = "Original PDFs, extracted pages, and versions stay on-device. Your Paper backend access token is encrypted with Android Keystore, though local encryption cannot guarantee absolute protection on a rooted or compromised device.",
        rename = "Rename",
        duplicate = "Duplicate",
        delete = "Delete",
        cancel = "Cancel",
        confirm = "Confirm",
        savedLabel = "Saved",
        issuesLabel = "Quality Alerts",
        language = AppLanguage.EN
    )
}
