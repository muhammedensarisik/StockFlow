package com.stockflow.app.ui

import android.graphics.Typeface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * "Night shift": built for dim warehouses and basements. Dark ground so the screen does not glare,
 * one signal colour (orange) for what belongs to THIS device, big tabular numbers you can read
 * from arm's length. Fonts are the phone's own (no download): condensed sans and monospace.
 */
object Night {
    val Ground = Color(0xFF14171B)
    val Panel = Color(0xFF1F242A)
    val Raised = Color(0xFF2C333B)
    val Line = Color(0xFF4A525C)
    val Text = Color(0xFFE7E9EC)
    val Muted = Color(0xFFA7AEB7)
    val Faint = Color(0xFF8C939C)
    val Signal = Color(0xFFFF8A3D)   // this device: my quota, pending work, main actions
    val Free = Color(0xFF6E7781)     // stock nobody holds
    val Ok = Color(0xFF7DD3A8)       // confirmed by the server
    val Alarm = Color(0xFFFF6B6B)    // rejected or needs a shelf count
}

val Condensed = FontFamily(Typeface.create("sans-serif-condensed", Typeface.NORMAL))
val Mono = FontFamily.Monospace

private val type = Typography(
    headlineMedium = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Bold, fontSize = 28.sp),
    headlineSmall = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Bold, fontSize = 24.sp),
    titleMedium = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Bold, fontSize = 18.sp),
    titleSmall = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Bold, fontSize = 15.sp),
    bodyLarge = TextStyle(fontFamily = Condensed, fontSize = 16.sp),
    bodyMedium = TextStyle(fontFamily = Condensed, fontSize = 15.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Condensed, fontSize = 13.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Bold, fontSize = 16.sp),
    labelMedium = TextStyle(fontFamily = Mono, fontSize = 12.sp),
    labelSmall = TextStyle(fontFamily = Condensed, fontSize = 12.sp, letterSpacing = 1.5.sp),
)

/** Big numbers: same width per digit, so columns of stock line up. */
fun numberStyle(size: Int, color: Color = Night.Text) =
    TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = size.sp, color = color)

@Composable
fun NightTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Night.Signal, onPrimary = Night.Ground,
            secondary = Night.Free, onSecondary = Night.Text,
            background = Night.Ground, onBackground = Night.Text,
            surface = Night.Panel, onSurface = Night.Text,
            surfaceVariant = Night.Raised, onSurfaceVariant = Night.Muted,
            surfaceContainerHigh = Night.Panel, surfaceContainer = Night.Panel,
            outline = Night.Line, error = Night.Alarm, onError = Night.Ground,
        ),
        typography = type,
        content = content,
    )
}
