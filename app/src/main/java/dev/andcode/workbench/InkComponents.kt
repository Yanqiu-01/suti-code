package dev.andcode.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun InkGroup(content: @Composable ColumnScope.() -> Unit) {
  Surface(
    Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .48f)),
  ) {
    Column(content = content)
  }
}

@Composable
internal fun InkRule() {
  HorizontalDivider(
    Modifier.padding(start = 64.dp, end = 16.dp),
    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .42f),
  )
}

@Composable
internal fun InkEntry(
  kind: String,
  label: String,
  detail: String = "",
  modifier: Modifier = Modifier,
  compact: Boolean = false,
  onClick: () -> Unit,
) {
  val c = MaterialTheme.colorScheme
  Row(
    modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClick = onClick)
      .heightIn(min = if (compact) 50.dp else if (detail.isBlank()) 56.dp else 64.dp)
      .padding(horizontal = 15.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    InkBadge(kind, compact)
    Column(Modifier.weight(1f)) {
      Text(
        label,
        style =
          if (compact) MaterialTheme.typography.titleSmall
          else MaterialTheme.typography.titleMedium,
        color = c.onSurface,
        fontWeight = FontWeight.Medium,
      )
      if (detail.isNotBlank())
        Text(
          detail,
          color = c.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
    }
    Glyph("forward", Modifier.size(16.dp))
  }
}

@Composable
internal fun InkSearch(
  value: String,
  hint: String,
  modifier: Modifier = Modifier,
  change: (String) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  BasicTextField(
    value,
    change,
    modifier
      .fillMaxWidth()
      .background(c.surfaceVariant.copy(alpha = .86f), InkLayout.row)
      .semantics { contentDescription = hint },
    singleLine = true,
    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.onSurface),
    cursorBrush = SolidColor(c.primary),
    decorationBox = { field ->
      Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Glyph("search", Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp)) {
          if (value.isEmpty())
            Text(
              hint,
              style = MaterialTheme.typography.bodyMedium,
              color = c.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          field()
        }
        if (value.isNotEmpty())
          IconButton(
            onClick = { change("") },
            modifier = Modifier.semantics { contentDescription = "清除搜索" },
          ) {
            Glyph("close", Modifier.size(19.dp))
          }
      }
    },
  )
}

@Composable
internal fun InkBadge(kind: String, compact: Boolean = false) {
  val c = MaterialTheme.colorScheme
  Box(
    Modifier.size(if (compact) 32.dp else 36.dp)
      .background(c.surfaceVariant.copy(alpha = .68f), InkLayout.row),
    contentAlignment = Alignment.Center,
  ) {
    Glyph(kind, Modifier.size(20.dp))
  }
}
