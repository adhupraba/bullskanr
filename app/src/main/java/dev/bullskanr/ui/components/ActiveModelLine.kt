package dev.bullskanr.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bullskanr.pipeline.ActiveModel

/** Which model is reading news in a running analysis: "CLOUD OpenAI · gpt-6-luna" or "ON PHONE gemma-… · GPU", plus why it switched. */
@Composable
fun ActiveModelLine(
    model: ActiveModel,
    modifier: Modifier = Modifier,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            if (model.onPhone) "ON PHONE" else "CLOUD",
            modifier =
                Modifier
                    .background(if (model.onPhone) scheme.tertiaryContainer else scheme.primaryContainer, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            color = if (model.onPhone) scheme.onTertiaryContainer else scheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(model.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    model.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.tertiary) }
}
