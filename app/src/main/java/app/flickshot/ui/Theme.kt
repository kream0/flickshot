package app.flickshot.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.flickshot.R

/** Nothing OS look, like the owner's other apps: black, white, greys, one red. */
object C {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF0D0D0D)
    val SurfaceHigh = Color(0xFF1A1A1A)
    val Outline = Color(0xFF2B2B2B)
    val White = Color(0xFFFFFFFF)
    val Dim = Color(0xFF9B9B9B)
    val Faint = Color(0xFF5A5A5A)
    val Red = Color(0xFFD71921)
    val Ok = Color(0xFF35D07F)
}

object Fonts {
    /** Dot-matrix display face (Doto) standing in for Nothing's NDot. */
    val Dot = FontFamily(Font(R.font.doto_black, FontWeight.Black))
    val Mono = FontFamily(
        Font(R.font.space_mono_regular, FontWeight.Normal),
        Font(R.font.space_mono_bold, FontWeight.Bold),
    )
}

/** Text styles. All carry a dark shadow, so they read over the camera image. */
object T {
    private val shade = Shadow(Color(0xD9000000), Offset(0f, 2f), blurRadius = 8f)
    val Huge = TextStyle(fontFamily = Fonts.Dot, fontWeight = FontWeight.Black, fontSize = 64.sp, color = C.White, shadow = shade)
    val Big = TextStyle(fontFamily = Fonts.Dot, fontWeight = FontWeight.Black, fontSize = 40.sp, color = C.White, shadow = shade)
    val Mid = TextStyle(fontFamily = Fonts.Dot, fontWeight = FontWeight.Black, fontSize = 26.sp, color = C.White, shadow = shade)
    val Label = TextStyle(fontFamily = Fonts.Mono, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.5.sp, color = C.Dim, shadow = shade)
    val Body = TextStyle(fontFamily = Fonts.Mono, fontSize = 14.sp, color = C.White, shadow = shade)
    val Small = TextStyle(fontFamily = Fonts.Mono, fontSize = 11.sp, color = C.Dim, shadow = shade)
}
