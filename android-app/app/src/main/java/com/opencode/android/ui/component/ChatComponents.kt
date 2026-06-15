package com.opencode.android.ui.component

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.opencode.android.ui.screen.chat.ChatDisplayMessage
import com.opencode.android.ui.screen.chat.ChatDisplayPart
import com.opencode.android.ui.screen.chat.MessagePhase
import com.opencode.android.ui.theme.LocalOcColors
import com.opencode.android.ui.theme.OcUserBubbleShape
import com.opencode.android.ui.theme.OcType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import androidx.compose.ui.res.stringResource
import com.opencode.android.R

data class QuestionOption(
    val label: String,
    val description: String = "",
    val value: String = label,
)

data class QuestionPrompt(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val options: List<QuestionOption> = emptyList(),
    /**
     * The agent that originated this question (usually a subagent via the
     * `task` tool). When non-null, the answer is routed back to this agent
     * instead of always falling back to the orchestrator. May be null when the
     * question came from the orchestrator itself.
     */
    val originatingAgent: String? = null,
)

@Composable
fun MessageBubble(
    message: ChatDisplayMessage,
    onSubagentClick: ((sessionId: String, agentName: String) -> Unit)? = null,
    onQuestionClick: ((QuestionPrompt) -> Unit)? = null,
) {
    val isUser = message.role == "user"
    val c = LocalOcColors.current

    fun partHasVisibleContent(type: String, text: String?): Boolean {
        return when (type) {
            "text", "reasoning" -> !text.isNullOrBlank()
            "file", "image", "tool", "tool-invocation", "tool-result", "question", "ask", "input", "choice" -> true
            else -> false
        }
    }

    // Separate text from file/image parts
    val textParts = message.visibleParts.filter { it.type == "text" && !it.text.isNullOrBlank() }
    val mediaParts = message.visibleParts.filter { it.type == "file" || it.type == "image" }
    val hasVisiblePartContent = message.visibleParts.any { part ->
        partHasVisibleContent(part.type, part.text)
    }
    val hasDeferredPartContent = !isUser && message.deferredParts.any { part ->
        partHasVisibleContent(part.type, part.text)
    }
    val hasActiveStreamingSlot = !isUser && message.phase == MessagePhase.Streaming
    if (!hasVisiblePartContent && !hasDeferredPartContent && !hasActiveStreamingSlot) return

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        if (isUser) {
            // ── Agent tag (shown when sent to a specific subagent) ──
            val agentTag = message.agent?.takeIf { it != "orchestrator" && it != "build" && it != "plan" }
            if (agentTag != null) {
                Text(
                    "→ @$agentTag",
                    style = OcType.mono.copy(fontSize = 11.sp),
                    color = c.accent,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }

            // ── Text bubble (dark, right-aligned) ──
            if (textParts.isNotEmpty()) {
                Box(
                    Modifier
                        .widthIn(max = 310.dp)
                        .background(c.userBg, OcUserBubbleShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    SelectionContainer {
                        Column {
                            textParts.forEachIndexed { textIndex, part ->
                                val isUserBgDark = (c.userBg.red + c.userBg.green + c.userBg.blue) / 3f < 0.5f
                                val userCodeBg = if (isUserBgDark) {
                                    c.userBg.copy(
                                        red = (c.userBg.red + 0.08f).coerceAtMost(1f),
                                        green = (c.userBg.green + 0.08f).coerceAtMost(1f),
                                        blue = (c.userBg.blue + 0.08f).coerceAtMost(1f),
                                    )
                                } else {
                                    c.userBg.copy(
                                        red = (c.userBg.red - 0.06f).coerceAtLeast(0f),
                                        green = (c.userBg.green - 0.06f).coerceAtLeast(0f),
                                        blue = (c.userBg.blue - 0.06f).coerceAtLeast(0f),
                                    )
                                }
                                MarkdownText(
                                    text = part.text ?: "",
                                    style = OcType.body.copy(color = c.userInk),
                                    textColor = c.userInk,
                                    codeBg = userCodeBg,
                                    contentKey = "${message.renderId}:${part.renderId}",
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                    }
                }
            }

            // ── Media attachments below bubble ──
            mediaParts.forEach { part ->
                val isImage = part.type == "image"
                    || part.mime?.startsWith("image/") == true
                    || (part.url?.contains("base64,") == true && part.mime == null)
                if (isImage) {
                    val bitmap = remember(part.url, part.text) {
                        try {
                            val dataUri = part.url ?: part.text ?: ""
                            val base64Data = dataUri.substringAfter("base64,")
                            if (base64Data.isNotEmpty()) {
                                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            } else null
                        } catch (_: Exception) { null }
                    }
                    if (bitmap != null) {
                        UserImageAttachment(bitmap)
                    }
                } else {
                    val name = part.filename ?: part.mime ?: "file"
                    FileCapsule(name)
                }
            }

            Spacer(Modifier.height(4.dp))
        } else {
            // Assistant: ZERO decoration — no background, no bubble, just content
            Column(Modifier.fillMaxWidth(0.92f)) {
                // Signature line — shows agent name when routed to subagent
                val agentName = message.agent
                val isSub = agentName != null && agentName != "orchestrator" && agentName != "build" && agentName != "plan"
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text("</>", style = OcType.mono.copy(fontSize = OcType.mono.fontSize), color = c.accent)
                    Text(
                        if (isSub) "@$agentName" else "opencode",
                        style = OcType.monoStrong,
                        color = if (isSub) c.accent else c.ink3,
                    )
                }
                Spacer(Modifier.height(8.dp))

                val renderedPartIds = mutableSetOf<String>()
                val hasTextOutput = message.visibleParts.any { it.type == "text" && !it.text.isNullOrBlank() }
                val hasReasoningOutput = message.visibleParts.any { it.type == "reasoning" && !it.text.isNullOrBlank() }
                val isActivelyGenerating = message.phase == MessagePhase.Streaming || message.phase == MessagePhase.Settling
                var textIndex = 0
                message.visibleParts.forEach { part ->
                    renderedPartIds += part.renderId
                    when (part.type) {
                        "text" -> {
                            val currentTextIndex = textIndex++
                            val text = part.text.orEmpty()
                            if (text.isBlank()) {
                                if (message.phase == MessagePhase.Streaming) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        OnlineDot()
                                        Text(stringResource(R.string.chat_thinking), style = OcType.mono, color = c.ink3)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                }
                            } else {
                                SelectionContainer {
                                    MarkdownText(
                                        text = text,
                                        style = OcType.body,
                                        contentKey = "${message.renderId}:${part.renderId}:$currentTextIndex",
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        "tool", "tool-invocation", "tool-result" -> AssistantToolPart(part, message.agent, onSubagentClick, onQuestionClick)
                        "question", "ask", "input", "choice" -> {
                            part.toQuestionPrompt()?.let { prompt ->
                                val withAgent = prompt.copy(originatingAgent = message.agent)
                                QuestionRequestCard(withAgent, onClick = { onQuestionClick?.invoke(withAgent) })
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        "step-start" -> { /* skip */ }
                        "step-finish" -> { /* skip */ }
                        "reasoning" -> {
                            val text = part.text ?: ""
                            if (text.isNotBlank()) {
                                ThinkingBlock(
                                    text = text,
                                    chars = text.length,
                                    defaultExpanded = isActivelyGenerating,
                                )
                            }
                        }
                    }
                }
                if (!isActivelyGenerating && !hasTextOutput && hasReasoningOutput) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.chat_no_final_text),
                        style = OcType.mono,
                        color = c.ink4,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (isActivelyGenerating) {
                    message.deferredParts
                        .filter { it.renderId !in renderedPartIds }
                        .filter { it.type == "tool" || it.type == "tool-invocation" || it.type == "tool-result" }
                        .forEach { part -> AssistantToolPart(part, message.agent, onSubagentClick, onQuestionClick) }
                }
            }
        }
    }
}

@Composable
private fun AssistantToolPart(
    part: ChatDisplayPart,
    messageAgent: String?,
    onSubagentClick: ((sessionId: String, agentName: String) -> Unit)?,
    onQuestionClick: ((QuestionPrompt) -> Unit)?,
) {
    if (part.isQuestionLike()) {
        part.toQuestionPrompt()?.let { prompt ->
            val withAgent = prompt.copy(originatingAgent = messageAgent)
            QuestionRequestCard(withAgent, onClick = { onQuestionClick?.invoke(withAgent) })
            Spacer(Modifier.height(3.dp))
            return
        }
    }
    when (part.type) {
        "tool" -> {
            val toolName = part.tool ?: "tool"
            val inputObj = part.state?.input
            val subagentType = inputObj?.get("subagent_type")?.toString()?.trim('"')
            // Metadata.sessionId = actual subtask session ID
            // Top-level part.sessionID = parent session ID
            val subSid = part.state?.metadata?.get("sessionId")?.toString()?.trim('"')
                ?: part.sessionID

            if (toolName == "task" || toolName == "subtask") {
                val agentLabel = subagentType ?: toolName
                SubagentCapsule(
                    agent = agentLabel,
                    status = normalizedToolStatus(part.state?.status),
                    onClick = if (onSubagentClick != null)
                        {{ onSubagentClick(subSid ?: "", agentLabel) }}
                    else null,
                )
            } else {
                val arg = inputObj?.entries?.firstOrNull()?.value?.toString()?.trim('"')?.take(60)
                    ?: ""
                val inputDetail = inputObj?.entries?.joinToString("\n") { (k, v) ->
                    "$k: ${v.toString().trim('"')}"
                }
                ToolCallRow(
                    tool = toolName,
                    arg = arg,
                    status = normalizedToolStatus(part.state?.status),
                    output = part.state?.output,
                    input = inputDetail,
                )
            }
        }
        "tool-invocation" -> ToolCallRow(
            tool = part.type,
            arg = part.text ?: "",
            status = "run",
        )
        "tool-result" -> ToolCallRow(
            tool = part.type,
            arg = part.text ?: "",
            status = "done",
        )
    }
    Spacer(Modifier.height(3.dp))
}

private fun normalizedToolStatus(status: String?): String {
    return when (status?.lowercase()) {
        "completed", "done", "success", "succeeded" -> "done"
        "running", "run", "queued", "pending", "started", "in_progress" -> "run"
        else -> status?.ifBlank { null } ?: "run"
    }
}

private fun String.isQuestionToolName(): Boolean =
    lowercase() in setOf("question", "ask", "input", "choice", "select", "confirm")

internal fun ChatDisplayPart.isQuestionLike(): Boolean =
    type in setOf("question", "ask", "input", "choice") ||
        tool?.isQuestionToolName() == true

internal fun ChatDisplayPart.toQuestionPrompt(): QuestionPrompt? {
    val input = state?.input
    val metadata = state?.metadata
    val title = firstString(input, metadata, "question", "title", "prompt", "message", "text")
        ?: text?.takeIf { it.isNotBlank() }
        ?: state?.title?.takeIf { it.isNotBlank() }
        ?: return null
    val subtitle = firstString(input, metadata, "subtitle", "description", "hint").orEmpty()
    val options = parseQuestionOptions(input, metadata)
    return QuestionPrompt(
        id = callID ?: serverPartId ?: renderId,
        title = title,
        subtitle = subtitle,
        options = options,
    )
}

private fun firstString(input: JsonObject?, metadata: JsonObject?, vararg keys: String): String? {
    return listOf(input, metadata)
        .filterNotNull()
        .firstNotNullOfOrNull { obj ->
            keys.firstNotNullOfOrNull { key ->
                obj[key]?.asPlainString()?.takeIf { it.isNotBlank() }
            }
    }
}

private fun parseQuestionOptions(vararg containers: JsonObject?): List<QuestionOption> {
    val items = containers
        .filterNotNull()
        .firstNotNullOfOrNull { container ->
            (container["options"] ?: container["choices"] ?: container["answers"]) as? JsonArray
        }
        ?: return emptyList()
    return items.mapNotNull { item ->
        when (item) {
            is JsonPrimitive -> item.contentOrNull?.takeIf { it.isNotBlank() }?.let { QuestionOption(it) }
            is JsonObject -> {
                val label = (item["label"] ?: item["title"] ?: item["text"] ?: item["name"])
                    ?.asPlainString()
                    ?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val value = (item["value"] ?: item["id"])?.asPlainString()?.takeIf { it.isNotBlank() } ?: label
                val description = (item["description"] ?: item["subtitle"] ?: item["hint"])?.asPlainString().orEmpty()
                QuestionOption(label = label, description = description, value = value)
            }
            else -> null
        }
    }
}

private fun kotlinx.serialization.json.JsonElement.asPlainString(): String? =
    when (this) {
        is JsonPrimitive -> contentOrNull
        else -> toString().trim('"')
    }

@Composable
private fun QuestionRequestCard(prompt: QuestionPrompt, onClick: () -> Unit) {
    val c = LocalOcColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.4.dp, c.accent, RoundedCornerShape(14.dp))
            .background(c.accent.copy(alpha = 0.04f), RoundedCornerShape(14.dp))
            .pressable { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .border(2.dp, c.accent, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(8.dp).background(c.accent, RoundedCornerShape(4.dp)))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.chat_question_card_title), style = OcType.bodyStrong, color = c.ink)
            Text(
                prompt.title,
                style = OcType.secondary,
                color = c.ink3,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("›", style = OcType.title, color = c.accent)
    }
}

@Composable
fun QuestionAnswerSheet(
    prompt: QuestionPrompt,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    val c = LocalOcColors.current
    var selected by remember(prompt.id) { mutableStateOf<QuestionOption?>(null) }
    var custom by remember(prompt.id) { mutableStateOf("") }
    val effectiveAnswer = selected?.value ?: custom.trim()
    val canSubmit = effectiveAnswer.isNotBlank()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints {
            val sheetMaxHeight = maxHeight * 0.88f
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f))
                    .pressable { onDismiss() },
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = sheetMaxHeight)
                        .pressable { }
                        .background(c.surface, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                        .padding(top = 10.dp),
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(width = 42.dp, height = 4.dp)
                            .background(c.line2, RoundedCornerShape(2.dp)),
                    )
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 22.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("1/1 ${stringResource(R.string.chat_question_count_suffix)}", style = OcType.mono, color = c.ink3)
                        Text(prompt.title, style = OcType.title, color = c.ink)
                        Text(
                            prompt.subtitle.ifBlank { stringResource(R.string.chat_question_choose_answer) },
                            style = OcType.secondary,
                            color = c.ink3,
                        )
                        prompt.options.forEach { option ->
                            QuestionOptionRow(
                                option = option,
                                selected = selected == option,
                                onClick = {
                                    selected = option
                                    custom = ""
                                },
                            )
                        }
                        QuestionCustomAnswerRow(
                            value = custom,
                            selected = selected == null && custom.isNotBlank(),
                            onValueChange = {
                                custom = it
                                selected = null
                            },
                        )
                    }
                    Hairline()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 22.dp, vertical = 16.dp)
                            .navigationBarsPadding(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.chat_question_ignore),
                            style = OcType.bodyStrong,
                            color = c.ink2,
                            modifier = Modifier.pressable { onDismiss() },
                        )
                        Spacer(Modifier.weight(1f))
                        Box(
                            Modifier
                                .height(48.dp)
                                .width(112.dp)
                                .background(if (canSubmit) c.accent else c.ink4.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                .pressable(enabled = canSubmit) { onSubmit(effectiveAnswer) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.chat_question_submit),
                                style = OcType.bodyStrong,
                                color = if (canSubmit) c.accentInk else c.surface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionOptionRow(option: QuestionOption, selected: Boolean, onClick: () -> Unit) {
    val c = LocalOcColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) c.accent else c.line2, RoundedCornerShape(14.dp))
            .background(if (selected) c.accent.copy(alpha = 0.06f) else c.raised, RoundedCornerShape(14.dp))
            .pressable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .border(2.dp, if (selected) c.accent else c.line2, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(c.accent, RoundedCornerShape(4.dp)))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(option.label, style = OcType.bodyStrong, color = c.ink)
            if (option.description.isNotBlank()) {
                Text(option.description, style = OcType.secondary, color = c.ink3)
            }
        }
    }
}

@Composable
private fun QuestionCustomAnswerRow(
    value: String,
    selected: Boolean,
    onValueChange: (String) -> Unit,
) {
    val c = LocalOcColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) c.accent else c.line2, RoundedCornerShape(14.dp))
            .background(if (selected) c.accent.copy(alpha = 0.06f) else c.raised, RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(
            Modifier
                .size(24.dp)
                .border(2.dp, if (selected) c.accent else c.line2, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(c.accent, RoundedCornerShape(4.dp)))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            textStyle = OcType.bodyStrong.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.chat_question_custom_title), style = OcType.bodyStrong, color = c.ink)
                        Text(stringResource(R.string.chat_question_custom_placeholder), style = OcType.secondary, color = c.ink4)
                    }
                }
                inner()
            },
        )
    }
}

// ── User image attachment: rendered below bubble, tap for full-screen ──

@Composable
private fun UserImageAttachment(bitmap: androidx.compose.ui.graphics.ImageBitmap) {
    var showOverlay by remember { mutableStateOf(false) }

        Image(
        bitmap, stringResource(R.string.cd_attached_image),
        Modifier
            .padding(top = 6.dp)
            .widthIn(max = 140.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { showOverlay = true },
        contentScale = ContentScale.FillWidth,
    )

    if (showOverlay) {
        ImageOverlay(bitmap) { showOverlay = false }
    }
}

// ── Full-screen image overlay with swipe to dismiss ──

@Composable
private fun ImageOverlay(
    bitmap: androidx.compose.ui.graphics.ImageBitmap,
    onDismiss: () -> Unit,
) {
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 150.dp.toPx() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { onDismiss() }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (kotlin.math.abs(dragOffset) > dismissThresholdPx) {
                                onDismiss()
                            } else {
                                dragOffset = 0f
                            }
                        },
                        onVerticalDrag = { _, dragAmount ->
                            dragOffset += dragAmount
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap, null,
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = dragOffset
                        alpha = 1f - (kotlin.math.abs(dragOffset) / (dismissThresholdPx * 2)).coerceIn(0f, 1f)
                    },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

// ── File attachment capsule: icon + truncated filename ──

@Composable
fun FileCapsule(filename: String, modifier: Modifier = Modifier) {
    val c = LocalOcColors.current
    Row(
        modifier
            .padding(top = 6.dp)
            .widthIn(max = 240.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(c.surface2)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(
            Icons.Outlined.Description, "file",
            tint = c.ink3,
            modifier = Modifier.size(16.dp),
        )
        Text(
            filename,
            style = OcType.mono.copy(fontSize = 11.sp),
            color = c.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

// ── Subagent capsule: clickable pill showing agent name ──

private fun toShortAgent(agent: String): String = when (agent) {
    "orchestrator" -> "orch"
    "designer"    -> "dsn"
    "fixer"       -> "fix"
    "explorer"    -> "exp"
    "librarian"   -> "lib"
    "oracle"      -> "ora"
    "councillor"  -> "cou"
    "code"        -> "code"
    "plan"        -> "plan"
    "build"       -> "build"
    "subtask"     -> "sub"
    else          -> agent.take(4)
}

@Composable
private fun SubagentCapsule(agent: String, status: String, onClick: (() -> Unit)?) {
    val c = LocalOcColors.current
    val short = toShortAgent(agent)
    val isRunning = status == "run" || status == "running" || status == "queued"

    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.accent.copy(alpha = 0.10f))
            .then(if (onClick != null) Modifier.pressable { onClick() } else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isRunning) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(c.accent, RoundedCornerShape(3.dp)),
            )
        }
        Text(
            "@$short",
            style = OcType.mono.copy(fontSize = 11.sp),
            color = c.accent,
        )
        Text(
            if (isRunning) stringResource(R.string.chat_running) else stringResource(R.string.chat_done),
            style = OcType.mono.copy(fontSize = 10.sp),
            color = c.ink4,
        )
    }
}

@Composable
fun StreamingBubble(text: String, useMarkdown: Boolean = false) {
    val c = LocalOcColors.current

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Column(Modifier.fillMaxWidth(0.92f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text("</>", style = OcType.mono, color = c.accent)
                Text("opencode", style = OcType.monoStrong, color = c.ink3)
            }
            Spacer(Modifier.height(8.dp))
            if (useMarkdown) {
                // Pre-render as markdown during transition window — matches final MessageBubble layout
                MarkdownText(text = text, style = OcType.body)
            } else {
                // Plain Text during active streaming — cheap, no re-parse per delta
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = text,
                        modifier = Modifier.weight(1f),
                        style = OcType.body,
                        color = c.ink,
                    )
                    BlinkingCursor()
                }
            }
        }
    }
}

@Composable
fun EmptyChatState(onSuggestionClick: (String) -> Unit) {
    val c = LocalOcColors.current

    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("opencode", style = OcType.brand, color = c.ink)
            BlinkingCursor(color = c.accent)
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.chat_empty_prompt), style = OcType.titleL, color = c.ink)
        Spacer(Modifier.height(28.dp))

        val suggestions = listOf(
            stringResource(R.string.chat_suggest_explain),
            stringResource(R.string.chat_suggest_bugs),
            stringResource(R.string.chat_suggest_feature),
        )
        suggestions.forEach { text ->
            Box(
                Modifier
                    .padding(vertical = 4.dp)
                    .pressable { onSuggestionClick(text) }
                    .background(c.surface2, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(text, style = OcType.secondary, color = c.ink2)
            }
        }
    }
}
