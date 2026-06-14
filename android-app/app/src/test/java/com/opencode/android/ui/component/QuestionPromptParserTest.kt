package com.opencode.android.ui.component

import com.opencode.android.data.model.ToolState
import com.opencode.android.ui.screen.chat.ChatDisplayPart
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionPromptParserTest {
    @Test
    fun toolInvocationQuestionParsesToPrompt() {
        val part = ChatDisplayPart(
            renderId = "tool-invocation:q1",
            type = "tool-invocation",
            tool = "question",
            callID = "q1",
            state = ToolState(
                input = buildJsonObject {
                    put("question", "What should I do next?")
                    put("options", buildJsonArray {
                        add(buildJsonObject {
                            put("label", "Fix bug")
                            put("description", "Patch the current issue")
                            put("value", "fix")
                        })
                    })
                },
            ),
        )

        val prompt = part.toQuestionPrompt()

        assertTrue(part.isQuestionLike())
        assertEquals("q1", prompt?.id)
        assertEquals("What should I do next?", prompt?.title)
        assertEquals(listOf("Fix bug"), prompt?.options?.map { it.label })
        assertEquals(listOf("fix"), prompt?.options?.map { it.value })
    }

    @Test
    fun questionOptionsCanComeFromMetadataWhenTitleComesFromInput() {
        val part = ChatDisplayPart(
            renderId = "tool:q2",
            type = "tool",
            tool = "question",
            callID = "q2",
            state = ToolState(
                input = buildJsonObject {
                    put("title", "Choose a direction")
                },
                metadata = buildJsonObject {
                    put("choices", buildJsonArray {
                        add("Improve existing project")
                        add("Create new project")
                    })
                },
            ),
        )

        val prompt = part.toQuestionPrompt()

        assertEquals("Choose a direction", prompt?.title)
        assertEquals(
            listOf("Improve existing project", "Create new project"),
            prompt?.options?.map { it.label },
        )
    }
}
