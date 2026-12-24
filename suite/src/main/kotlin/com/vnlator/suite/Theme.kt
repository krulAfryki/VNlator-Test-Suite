package com.vnlator.suite

import android.content.Context
import android.content.ContextWrapper
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/* The app's default ("Black") theme, repeated here: the app's theme class is not part of the contract. */

private val Colors = darkColorScheme(
    primary = Color(0xFFF4F4F6), onPrimary = Color(0xFF090A0D),
    primaryContainer = Color(0xFF303138), onPrimaryContainer = Color(0xFFF7F7F8),
    secondary = Color(0xFFC7C8CF), onSecondary = Color(0xFF111217),
    secondaryContainer = Color(0xFF24252B), onSecondaryContainer = Color(0xFFE7E7EA),
    background = Color(0xFF06070A), onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF101116), onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF1C1D23), onSurfaceVariant = Color(0xFFA8A9B1),
    outline = Color(0xFF41434D), outlineVariant = Color(0xFF2A2B32),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005)
)

private fun style(size: Int, line: Int, weight: FontWeight) =
    TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

private val Type = Typography(
    titleLarge = style(22, 28, FontWeight.Medium),
    titleMedium = style(17, 23, FontWeight.SemiBold),
    bodyLarge = style(16, 23, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    labelLarge = style(15, 20, FontWeight.Medium)
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(22.dp)
)

private tailrec fun Context.activity(): AppCompatActivity? = when (this) {
    is AppCompatActivity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
fun SuiteTheme(content: @Composable () -> Unit) {
    val activity = LocalContext.current.activity()
    DisposableEffect(activity) {
        activity?.window?.let { window ->
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = Colors.background.toArgb()
            window.navigationBarColor = Colors.background.toArgb()
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        onDispose { }
    }
    MaterialTheme(colorScheme = Colors, typography = Type, shapes = Corners) {
        Surface(color = Colors.background, contentColor = Colors.onBackground, content = content)
    }
}
