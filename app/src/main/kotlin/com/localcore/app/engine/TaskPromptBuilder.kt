package com.localcore.app.engine

import com.localcore.sdk.ChatMessage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Maps Gemini-Nano-equivalent turnkey task requests (summarize, rewrite, proofread, translate, prompt)
 * into clean system+user messages for llama.cpp chat template formatting.
 */
object TaskPromptBuilder {
    data class BuiltPrompt(
        val roles: Array<String>,
        val contents: Array<String>,
        val maxTokens: Int,
        val temperature: Float,
        val topP: Float,
        val repeatPenalty: Float,
        val jsonGrammar: Boolean,
    )

    fun build(requestJson: String): BuiltPrompt {
        val req = JSONObject(requestJson)
        val task = req.optString("task", "prompt").lowercase()
        val opts = req.optJSONObject("options") ?: JSONObject()

        val messages: List<ChatMessage> = when (task) {
            "summarize" -> {
                val input = req.optString("input", "").trim()
                val style = req.optString("style", "three_bullets")
                val styleInstruction = when (style) {
                    "one_bullet" -> "Summarize the text in a single concise, factual sentence."
                    "three_bullets" -> "Summarize the key points in 3 concise, factual bullet points."
                    "paragraph" -> "Summarize the text in one clear, cohesive paragraph."
                    "action_items" -> "Extract concrete action items, decisions, and key takeaways as concise bullet points."
                    else -> "Summarize the key points concisely."
                }
                listOf(
                    ChatMessage(
                        "system",
                        "You are an accurate on-device summarization assistant. $styleInstruction Do not invent facts or add preamble.",
                    ),
                    ChatMessage("user", input),
                )
            }

            "rewrite" -> {
                val input = req.optString("input", "").trim()
                val tone = req.optString("tone", "concise")
                val toneInstruction = when (tone) {
                    "concise" -> "Rewrite the text to be shorter, clearer, and more direct while preserving meaning."
                    "professional" -> "Rewrite the text in a clear, polished, professional tone."
                    "friendly" -> "Rewrite the text in a warm, natural, friendly tone."
                    "elaborate" -> "Expand the text slightly with clearer phrasing and helpful detail without inventing new facts."
                    else -> "Rephrase the text naturally while keeping the exact meaning."
                }
                listOf(
                    ChatMessage(
                        "system",
                        "You are an on-device writing assistant. $toneInstruction Output only the rewritten text with no explanation.",
                    ),
                    ChatMessage("user", input),
                )
            }

            "proofread" -> {
                val input = req.optString("input", "").trim()
                listOf(
                    ChatMessage(
                        "system",
                        "You are an on-device proofreading assistant. Fix spelling, grammar, and punctuation errors while preserving the author's voice and meaning. Output only the corrected text.",
                    ),
                    ChatMessage("user", input),
                )
            }

            "translate" -> {
                val input = req.optString("input", "").trim()
                val src = req.optString("sourceLang", "auto")
                val dst = req.optString("targetLang", "English")
                val srcClause = if (src.equals("auto", true) || src.isBlank()) "" else " from $src"
                listOf(
                    ChatMessage(
                        "system",
                        "You are an accurate on-device translator. Translate the user's text$srcClause into $dst. Output only the natural translation with no commentary.",
                    ),
                    ChatMessage("user", input),
                )
            }

            else -> {
                val arr = req.optJSONArray("messages") ?: JSONArray()
                val parsed = buildList {
                    for (i in 0 until arr.length()) {
                        val m = arr.getJSONObject(i)
                        add(ChatMessage(m.optString("role", "user"), m.optString("content", "")))
                    }
                }
                if (parsed.isEmpty()) {
                    listOf(ChatMessage("user", req.optString("input", "")))
                } else {
                    parsed
                }
            }
        }

        return BuiltPrompt(
            roles = messages.map { it.role }.toTypedArray(),
            contents = messages.map { it.content }.toTypedArray(),
            maxTokens = opts.optInt("maxTokens", 512).coerceIn(8, 4096),
            temperature = opts.optDouble("temperature", 0.4).toFloat().coerceIn(0f, 2f),
            topP = opts.optDouble("topP", 0.9).toFloat().coerceIn(0.05f, 1f),
            repeatPenalty = opts.optDouble("repeatPenalty", 1.08).toFloat().coerceIn(1f, 2f),
            jsonGrammar = opts.optBoolean("jsonGrammar", false),
        )
    }
}
