package io.github.asm0dey.ankim.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * The picture of a card, not much larger than a phone can show. Null when it can't be read. Not for the main thread.
 *
 * shortcut: ignores the rotation that a camera notes in a photo, use ImageDecoder once Android 9 is the oldest version.
 */
internal fun readPicture(
    mediaDir: File,
    name: String,
): ImageBitmap? {
    val file = File(mediaDir, name)
    if (file.parentFile != mediaDir) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    val screen = Resources.getSystem().displayMetrics
    options.inJustDecodeBounds = false
    // The whole picture has to fit, so the side that is tighter decides.
    options.inSampleSize =
        maxOf(options.outWidth / screen.widthPixels, options.outHeight / screen.heightPixels, 1).takeHighestOneBit()
    return BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
}

/** Whole, and never larger than a dp for each of its pixels. Decoration for TalkBack, because no deck says what is on it. */
@Composable
internal fun Picture(
    picture: ImageBitmap,
    modifier: Modifier = Modifier,
) = Image(
    picture,
    contentDescription = null,
    modifier
        .sizeIn(maxWidth = picture.width.dp, maxHeight = picture.height.dp)
        .aspectRatio(picture.width / picture.height.toFloat())
        .clip(RoundedCornerShape(16.dp)),
)

/** Puts the [picture] under the [content], in the room that this leaves. Scrolls when that isn't enough to see something. */
@Composable
internal fun AbovePicture(
    picture: ImageBitmap?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = Layout(
    content = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        if (picture != null) Picture(picture)
    },
    modifier,
) { parts, constraints ->
    val above = parts[0].measure(constraints.copy(minHeight = 0))
    val space = 16.dp.roundToPx()
    val room = (constraints.minHeight - above.height - space).coerceAtLeast(120.dp.roundToPx())
    val below = parts.getOrNull(1)?.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = room))
    val height = above.height + if (below == null) 0 else space + below.height
    layout(constraints.maxWidth, maxOf(height, constraints.minHeight)) {
        above.place(0, 0)
        below?.place((constraints.maxWidth - below.width) / 2, above.height + space)
    }
}
