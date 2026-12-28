package com.easytier.android.ui.screens.toml

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class TomlActionButtonStyle {
    Primary,
    Secondary,
}

@Composable
internal fun TomlActionButton(
    text: String,
    onClick: () -> Unit,
    palette: TomlPalette,
    modifier: Modifier = Modifier,
    style: TomlActionButtonStyle = TomlActionButtonStyle.Primary,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp),
    iconSpacing: Dp = 8.dp,
    contentColor: Color? = null,
    textStyle: TextStyle =
        MaterialTheme.typography.labelLarge.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.sp,
        ),
) {
    val defaultContainerColor =
        when (style) {
            TomlActionButtonStyle.Primary -> MaterialTheme.colorScheme.primary
            TomlActionButtonStyle.Secondary -> palette.secondaryButtonBg
        }
    val defaultContentColor =
        when (style) {
            TomlActionButtonStyle.Primary -> MaterialTheme.colorScheme.onPrimary
            TomlActionButtonStyle.Secondary -> MaterialTheme.colorScheme.onSurface
        }
    val resolvedContentColor = contentColor ?: defaultContentColor

    val colors =
        when (style) {
            TomlActionButtonStyle.Primary -> {
                ButtonDefaults.buttonColors(
                    containerColor = defaultContainerColor,
                    contentColor = resolvedContentColor,
                )
            }

            TomlActionButtonStyle.Secondary -> {
                ButtonDefaults.buttonColors(
                    containerColor = defaultContainerColor,
                    contentColor = resolvedContentColor,
                    disabledContainerColor = palette.secondaryButtonBg,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                )
            }
        }

    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        contentPadding = contentPadding,
        colors = colors,
        elevation =
            ButtonDefaults.buttonElevation(
                defaultElevation = 0.dp,
                pressedElevation = 0.dp,
                focusedElevation = 0.dp,
                hoveredElevation = 0.dp,
                disabledElevation = 0.dp,
            ),
        modifier = modifier.height(48.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(iconSpacing))
        }
        Text(
            text = text,
            style = textStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
