package together.ui

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.compose.resources.Font
import together.resources.Res
import together.resources.golos_text_bold
import together.resources.golos_text_medium
import together.resources.golos_text_regular

private val DefaultTypography = Typography()

@Composable
internal fun togetherTypography(): Typography {
    val golosText = FontFamily(
        Font(Res.font.golos_text_regular, FontWeight.Normal),
        Font(Res.font.golos_text_medium, FontWeight.Medium),
        Font(Res.font.golos_text_bold, FontWeight.Bold),
    )
    return with(DefaultTypography) {
        Typography(
            displayLarge = displayLarge.copy(fontFamily = golosText),
            displayMedium = displayMedium.copy(fontFamily = golosText),
            displaySmall = displaySmall.copy(fontFamily = golosText),
            headlineLarge = headlineLarge.copy(fontFamily = golosText),
            headlineMedium = headlineMedium.copy(fontFamily = golosText),
            headlineSmall = headlineSmall.copy(fontFamily = golosText),
            titleLarge = titleLarge.copy(fontFamily = golosText),
            titleMedium = titleMedium.copy(fontFamily = golosText),
            titleSmall = titleSmall.copy(fontFamily = golosText),
            bodyLarge = bodyLarge.copy(fontFamily = golosText),
            bodyMedium = bodyMedium.copy(fontFamily = golosText),
            bodySmall = bodySmall.copy(fontFamily = golosText),
            labelLarge = labelLarge.copy(fontFamily = golosText),
            labelMedium = labelMedium.copy(fontFamily = golosText),
            labelSmall = labelSmall.copy(fontFamily = golosText),
        )
    }
}
