package dev.primecd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage

@Composable
fun Artwork(url: Any?, size: Dp, modifier: Modifier = Modifier, shape: Shape = rounded(8.dp)) {
    val placeholder = @Composable {
        Box(Modifier.fillMaxSize().background(SurfaceHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, tint = Muted, modifier = Modifier.size(size / 2.5f))
        }
    }
    Box(modifier.size(size).clip(shape)) {
        if (url == null) placeholder()
        else SubcomposeAsyncImage(
            model = if (needsLetterboxCrop(url)) coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                .data(url).transformations(LetterboxCrop).build() else url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            loading = { placeholder() },
            error = { placeholder() },
        )
    }
}

@Composable
fun TrackRow(
    title: String,
    subtitle: String,
    artwork: Any?,
    trailing: String? = null,
    active: Boolean = false,
    extra: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    if (Term.on) {
        // A line of text, like a list in a terminal.
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick)
                .background(if (active) Accent.copy(alpha = 0.12f) else Color.Transparent)
                .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (active) "> " else "  ", color = Accent, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (active) Accent else OnBackground)
                Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (trailing != null) Text(" $trailing", color = Muted, style = MaterialTheme.typography.labelSmall)
            extra?.invoke()
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (active) Accent.copy(alpha = 0.08f) else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(artwork, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (active) Accent else MaterialTheme.colorScheme.onBackground,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Text(trailing, color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        extra?.invoke()
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String, onSubmit: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        placeholder = { Text(placeholder, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { if (Term.on) Text(">", color = Accent, fontWeight = FontWeight.Bold) else Icon(Icons.Default.Search, null, tint = Muted) },
        trailingIcon = {
            if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, "Очистить", tint = Muted) }
        },
        singleLine = true,
        shape = rounded(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
        keyboardActions = KeyboardActions(onSearch = { onSubmit?.invoke(); keyboard?.hide() }, onDone = { keyboard?.hide() }),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = SurfaceHigh, focusedBorderColor = Accent.copy(alpha = 0.6f),
            unfocusedContainerColor = Surface, focusedContainerColor = Surface,
        ),
    )
}

@Composable
fun CenterMessage(text: String, loading: Boolean = false, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (loading) {
            CircularProgressIndicator(color = Accent, modifier = Modifier.size(32.dp))
            Spacer(Modifier.size(16.dp))
        }
        Text(text, color = Muted, textAlign = TextAlign.Center)
        action?.let { Spacer(Modifier.size(16.dp)); it() }
    }
}

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
