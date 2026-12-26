package com.irlstream.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.irlstream.app.StreamController
import com.irlstream.app.chat.ChatMessage
import com.irlstream.app.chat.ChatPart

private val chatText = TextStyle(
    color = Color.White,
    fontSize = 12.sp,
    shadow = Shadow(Color.Black, blurRadius = 4f),
)

/** See-through Twitch chat on the phone's screen only (never in the stream), newest at the bottom. */
@Composable
fun ChatOverlay(controller: StreamController, modifier: Modifier) {
    val chat = controller.twitch.chat
    val listState = rememberLazyListState()
    // Follow new messages unless you scrolled up to read.
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= info.totalItemsCount - 2
        }
    }
    LaunchedEffect(chat.messages.size) {
        if (chat.messages.isNotEmpty() && atBottom) listState.scrollToItem(chat.messages.lastIndex)
    }
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x59000000))
            .padding(8.dp),
    ) {
        if (chat.status.isNotEmpty()) {
            Text(chat.status, style = chatText.copy(fontSize = 12.sp, color = Color(0xFFFFC107)))
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items(chat.messages, key = { it.id }) { ChatLine(it) }
        }
        ChatInput(controller)
    }
}

@Composable
private fun ChatLine(m: ChatMessage) {
    val inline = HashMap<String, InlineTextContent>()
    val text = buildAnnotatedString {
        if (m.system) {
            withStyle(SpanStyle(color = Color(0xFFB0B0B0))) { append(m.parts.joinToString("") { (it as? ChatPart.Text)?.text ?: "" }) }
            return@buildAnnotatedString
        }
        withStyle(SpanStyle(color = m.color?.let { Color(it) } ?: Color(0xFF9EC9FF), fontWeight = FontWeight.Bold)) {
            append(m.name)
        }
        append(": ")
        for (part in m.parts) {
            when (part) {
                is ChatPart.Text -> append(part.text)
                is ChatPart.Emote -> {
                    appendInlineContent(part.url, part.code)
                    inline.getOrPut(part.url) {
                        InlineTextContent(Placeholder(24.sp, 24.sp, PlaceholderVerticalAlign.Center)) {
                            AsyncImage(
                                model = part.url,
                                contentDescription = part.code,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
    Text(text, style = chatText, inlineContent = inline)
}

@Composable
private fun ChatInput(controller: StreamController) {
    val chat = controller.twitch.chat
    var draft by remember { mutableStateOf("") }
    fun send() {
        if (controller.twitch.chat.send(draft)) draft = ""
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x66000000))
            .padding(start = 10.dp),
    ) {
        if (chat.canSend) {
            BasicTextField(
                value = draft,
                onValueChange = { draft = it.take(500) },
                singleLine = true,
                textStyle = chatText,
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("Send a message", style = chatText.copy(color = Color(0xFFAAAAAA)))
                    inner()
                },
            )
            IconButton(onClick = { send() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = Color.White)
            }
        } else {
            Text(
                if (controller.twitch.login == null) "Sign in with Twitch in Settings › Chat to send" else "Connecting…",
                style = chatText.copy(fontSize = 12.sp, color = Color(0xFFAAAAAA)),
                modifier = Modifier.padding(vertical = 10.dp),
            )
        }
    }
}
