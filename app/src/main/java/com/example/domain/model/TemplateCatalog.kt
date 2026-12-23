package com.example.domain.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.example.ui.theme.AmiriFamily
import com.example.ui.theme.CairoFamily
import com.example.ui.theme.IbmPlexArabicFamily
import com.example.ui.theme.PlusJakartaFamily

data class DesignTemplate(
    val id: TemplateId,
    val nameAr: String,
    val nameFr: String,
    val nameEn: String,
    val subtitleAr: String,
    val subtitleEn: String,
    val primaryHex: String,
    val accentHex: String,
    val pageBgHex: String,
    val bodyTextHex: String,
    val tableHeaderBgHex: String,
    val tableBorderHex: String,
    val headingFontKey: String,
    val bodyFontKey: String,
    val marginPt: Float,
    val headingAccentBar: Boolean,
    val showDecorativeRule: Boolean
) {
    val primaryColor: Color get() = Color(android.graphics.Color.parseColor(primaryHex))
    val accentColor: Color get() = Color(android.graphics.Color.parseColor(accentHex))
    val pageBgColor: Color get() = Color(android.graphics.Color.parseColor(pageBgHex))
    val bodyTextColor: Color get() = Color(android.graphics.Color.parseColor(bodyTextHex))
    val tableHeaderBgColor: Color get() = Color(android.graphics.Color.parseColor(tableHeaderBgHex))
    val tableBorderColor: Color get() = Color(android.graphics.Color.parseColor(tableBorderHex))

    val headingFontFamily: FontFamily
        get() = when (headingFontKey) {
            "amiri" -> AmiriFamily
            "cairo" -> CairoFamily
            "jakarta" -> PlusJakartaFamily
            else -> IbmPlexArabicFamily
        }

    val bodyFontFamily: FontFamily
        get() = when (bodyFontKey) {
            "amiri" -> AmiriFamily
            "cairo" -> CairoFamily
            "jakarta" -> PlusJakartaFamily
            else -> IbmPlexArabicFamily
        }

    fun localizedName(lang: AppLanguage): String = when (lang) {
        AppLanguage.AR -> nameAr
        AppLanguage.FR -> nameFr
        AppLanguage.EN -> nameEn
    }
}

object TemplateCatalog {
    val all: List<DesignTemplate> = listOf(
        DesignTemplate(
            id = TemplateId.MODERN_PRO,
            nameAr = "احترافي حديث",
            nameFr = "Moderne Pro",
            nameEn = "Modern Pro",
            subtitleAr = "توازن أنيق بين الوضوح والمساحات البيضاء",
            subtitleEn = "Crisp hierarchy with balanced whitespace",
            primaryHex = "#0F3D3E",
            accentHex = "#B7791F",
            pageBgHex = "#FFFFFF",
            bodyTextHex = "#1E2929",
            tableHeaderBgHex = "#0F3D3E",
            tableBorderHex = "#CFDCDC",
            headingFontKey = "cairo",
            bodyFontKey = "plex",
            marginPt = 42f,
            headingAccentBar = true,
            showDecorativeRule = true
        ),
        DesignTemplate(
            id = TemplateId.ACADEMIC,
            nameAr = "أكاديمي وبحثي",
            nameFr = "Académique",
            nameEn = "Academic",
            subtitleAr = "خطوط نسخ كلاسيكية مناسبة للأوراق والرسائل",
            subtitleEn = "Classical serif pairing for papers & theses",
            primaryHex = "#1B365D",
            accentHex = "#6B4F3B",
            pageBgHex = "#FFFEFA",
            bodyTextHex = "#1C1F26",
            tableHeaderBgHex = "#E8EDF5",
            tableBorderHex = "#BAC5D6",
            headingFontKey = "amiri",
            bodyFontKey = "amiri",
            marginPt = 48f,
            headingAccentBar = false,
            showDecorativeRule = true
        ),
        DesignTemplate(
            id = TemplateId.OFFICIAL,
            nameAr = "إداري ورسمي",
            nameFr = "Officiel",
            nameEn = "Official & Admin",
            subtitleAr = "صياغة رسمية للخطابات والمحاضر والعقود",
            subtitleEn = "Structured styling for decrees & contracts",
            primaryHex = "#243447",
            accentHex = "#8C6D1F",
            pageBgHex = "#FFFFFF",
            bodyTextHex = "#1B222A",
            tableHeaderBgHex = "#243447",
            tableBorderHex = "#CBD2D9",
            headingFontKey = "plex",
            bodyFontKey = "plex",
            marginPt = 44f,
            headingAccentBar = true,
            showDecorativeRule = true
        ),
        DesignTemplate(
            id = TemplateId.BOOKS,
            nameAr = "كتب ومراجع",
            nameFr = "Livres & Réf.",
            nameEn = "Books & Refs",
            subtitleAr = "ورق دافئ مريح للقراءة الطويلة والهوامش",
            subtitleEn = "Warm paper tone for extended reading",
            primaryHex = "#3E2C23",
            accentHex = "#A3682B",
            pageBgHex = "#FCF8F1",
            bodyTextHex = "#2C221D",
            tableHeaderBgHex = "#EFE6D8",
            tableBorderHex = "#D6C8B4",
            headingFontKey = "amiri",
            bodyFontKey = "amiri",
            marginPt = 50f,
            headingAccentBar = false,
            showDecorativeRule = true
        ),
        DesignTemplate(
            id = TemplateId.REPORTS,
            nameAr = "تقارير تنفيذية",
            nameFr = "Rapports",
            nameEn = "Executive Report",
            subtitleAr = "إبراز العناوين والجداول والإحصائيات",
            subtitleEn = "Bold headings built for KPIs & tables",
            primaryHex = "#0E4A52",
            accentHex = "#D96B27",
            pageBgHex = "#FFFFFF",
            bodyTextHex = "#1D282A",
            tableHeaderBgHex = "#0E4A52",
            tableBorderHex = "#C8DADD",
            headingFontKey = "cairo",
            bodyFontKey = "plex",
            marginPt = 40f,
            headingAccentBar = true,
            showDecorativeRule = false
        ),
        DesignTemplate(
            id = TemplateId.INVOICES,
            nameAr = "فواتير وجداول",
            nameFr = "Factures",
            nameEn = "Invoices & Data",
            subtitleAr = "شبكة جداول واضحة للأرقام والمبالغ",
            subtitleEn = "High-contrast grid for numbers & ledgers",
            primaryHex = "#1E3A2F",
            accentHex = "#2B7A5A",
            pageBgHex = "#FFFFFF",
            bodyTextHex = "#14201B",
            tableHeaderBgHex = "#1E3A2F",
            tableBorderHex = "#AFC7BD",
            headingFontKey = "plex",
            bodyFontKey = "plex",
            marginPt = 36f,
            headingAccentBar = true,
            showDecorativeRule = false
        ),
        DesignTemplate(
            id = TemplateId.EDITORIAL,
            nameAr = "مجلات ونشرات",
            nameFr = "Éditorial",
            nameEn = "Editorial",
            subtitleAr = "تباين جريء ولمسة إبداعية للمنشورات",
            subtitleEn = "Bold display typography for magazines",
            primaryHex = "#6B1D2F",
            accentHex = "#C48A2C",
            pageBgHex = "#FFFDFB",
            bodyTextHex = "#24191C",
            tableHeaderBgHex = "#6B1D2F",
            tableBorderHex = "#DFCBD0",
            headingFontKey = "cairo",
            bodyFontKey = "amiri",
            marginPt = 42f,
            headingAccentBar = true,
            showDecorativeRule = true
        ),
        DesignTemplate(
            id = TemplateId.MINIMAL,
            nameAr = "بسيط Minimal",
            nameFr = "Minimaliste",
            nameEn = "Minimal",
            subtitleAr = "أقصى درجات الصفاء والبساطة البصرية",
            subtitleEn = "Pure monochrome clarity with air",
            primaryHex = "#18181B",
            accentHex = "#52525B",
            pageBgHex = "#FFFFFF",
            bodyTextHex = "#27272A",
            tableHeaderBgHex = "#F4F4F5",
            tableBorderHex = "#D4D4D8",
            headingFontKey = "plex",
            bodyFontKey = "plex",
            marginPt = 48f,
            headingAccentBar = false,
            showDecorativeRule = false
        )
    )

    fun byId(id: TemplateId): DesignTemplate = all.firstOrNull { it.id == id } ?: all.first()
}
