package together.ui

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.compose.resources.Font
import together.resources.Res
import together.resources.manrope_bold
import together.resources.manrope_extra_bold
import together.resources.manrope_medium
import together.resources.manrope_regular

private val DefaultTypography = Typography()

@Composable
internal fun togetherTypography(): Typography {
    val manrope = FontFamily(
        Font(Res.font.manrope_regular, FontWeight.Normal),
        Font(Res.font.manrope_medium, FontWeight.Medium),
        Font(Res.font.manrope_bold, FontWeight.Bold),
        Font(Res.font.manrope_extra_bold, FontWeight.ExtraBold),
    )
    return with(DefaultTypography) {
        Typography(
            displayLarge = displayLarge.copy(fontFamily = manrope),
            displayMedium = displayMedium.copy(fontFamily = manrope),
            displaySmall = displaySmall.copy(fontFamily = manrope),
            headlineLarge = headlineLarge.copy(fontFamily = manrope),
            headlineMedium = headlineMedium.copy(fontFamily = manrope),
            headlineSmall = headlineSmall.copy(fontFamily = manrope),
            titleLarge = titleLarge.copy(fontFamily = manrope),
            titleMedium = titleMedium.copy(fontFamily = manrope),
            titleSmall = titleSmall.copy(fontFamily = manrope),
            bodyLarge = bodyLarge.copy(fontFamily = manrope),
            bodyMedium = bodyMedium.copy(fontFamily = manrope),
            bodySmall = bodySmall.copy(fontFamily = manrope),
            labelLarge = labelLarge.copy(fontFamily = manrope),
            labelMedium = labelMedium.copy(fontFamily = manrope),
            labelSmall = labelSmall.copy(fontFamily = manrope),
        )
    }
}
