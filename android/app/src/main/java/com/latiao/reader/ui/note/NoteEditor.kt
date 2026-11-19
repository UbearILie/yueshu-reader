package com.latiao.reader.ui.note
import com.latiao.reader.ui.theme.PressTextButton

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun NoteEditorDialog(
    quote: String,
    initialContent: String = "",
    onDismiss: () -> Unit,
    onSave: (quote: String, content: String) -> Unit
) {
    var quoteText by remember(quote) { mutableStateOf(quote) }
    var content by remember(initialContent) { mutableStateOf(initialContent) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialContent.isEmpty()) "写笔记" else "编辑笔记") },
        text = {
            Column {
                Text("摘录", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = quoteText,
                    onValueChange = { quoteText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    maxLines = 5
                )
                Spacer(Modifier.height(10.dp))
                Text("想法", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    placeholder = { Text("写下你的想法…") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    maxLines = 5
                )
            }
        },
        confirmButton = {
            PressTextButton(
                onClick = { onSave(quoteText, content) },
                enabled = content.isNotBlank() || quoteText.isNotBlank()
            ) { Text("保存") }
        },
        dismissButton = { PressTextButton(onClick = onDismiss) { Text("取消") } }
    )
}
