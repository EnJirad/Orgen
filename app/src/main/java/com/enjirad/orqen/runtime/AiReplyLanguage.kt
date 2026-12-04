package com.enjirad.orqen.runtime

import android.content.Context
import com.enjirad.orqen.data.AppPreferences

/**
 * Controls the language the agent answers in, independently from the app UI
 * language.
 *
 * The setting is deliberately separate from the interface language: someone may
 * read the UI in English but want the agent to explain things in Thai, or the
 * other way round. With no explicit choice the agent keeps deciding for itself,
 * which preserves the behaviour of earlier versions.
 */
object AiReplyLanguage {

    /** Empty means automatic; otherwise a language tag such as `th` or `en`. */
    fun selected(context: Context): String =
        runCatching { AppPreferences(context).aiReplyLanguage }.getOrDefault("").trim()

    /**
     * Instruction appended to every agent prompt, or null when the setting is
     * automatic. Written as a prompt fragment rather than a translated string so
     * the meaning is unambiguous whatever locale the app runs in.
     */
    fun directive(context: Context): String? = directiveFor(selected(context))

    fun directiveFor(languageCode: String): String? {
        val code = languageCode.trim()
        if (code.isEmpty() || code.equals("auto", ignoreCase = true)) return null
        val language = languageName(code) ?: return null
        val native = nativeName(code)
        val named = if (native.isNullOrBlank() || native == language) {
            language
        } else {
            "$language ($native)"
        }
        return buildString {
            appendLine("<response_language>")
            appendLine("The user chose $named as the language for everything you say.")
            appendLine("Write every reply, explanation, plan, summary, question and progress update in $named.")
            appendLine("This applies even when the user writes in another language, and even when the request, files or logs you read are in English.")
            appendLine("Keep code, commands, file paths, identifiers, log excerpts and quoted error text exactly as they are; do not translate them.")
            appendLine("Keep technical terms in English when a translation would confuse the user, so the answer stays easy to follow.")
            append("</response_language>")
        }
    }

    /** English name used inside the prompt, so the model never has to guess a code. */
    fun languageName(code: String): String? = when (code.lowercase()) {
        "en", "en-us", "en-gb" -> "English"
        "th", "th-th" -> "Thai"
        "es", "es-es" -> "Spanish"
        "zh", "zh-cn", "zh-hans", "zh-sg" -> "Simplified Chinese"
        "ar", "ar-sa" -> "Arabic"
        "hi", "hi-in" -> "Hindi"
        "ru", "ru-ru" -> "Russian"
        "el", "el-gr" -> "Greek"
        "fr", "fr-fr" -> "French"
        "de", "de-de" -> "German"
        "pt", "pt-br", "pt-pt" -> "Portuguese"
        "it", "it-it" -> "Italian"
        "ja", "ja-jp" -> "Japanese"
        "ko", "ko-kr" -> "Korean"
        "vi", "vi-vn" -> "Vietnamese"
        "id", "id-id", "in" -> "Indonesian"
        "ms", "ms-my" -> "Malay"
        "tr", "tr-tr" -> "Turkish"
        "nl", "nl-nl" -> "Dutch"
        "pl", "pl-pl" -> "Polish"
        "sv", "sv-se" -> "Swedish"
        "uk", "uk-ua" -> "Ukrainian"
        "fa", "fa-ir" -> "Persian"
        "he", "he-il", "iw" -> "Hebrew"
        "bn", "bn-bd" -> "Bengali"
        "ur", "ur-pk" -> "Urdu"
        "tl", "fil" -> "Filipino"
        else -> null
    }

    /** Native spelling shown in the picker and inside the prompt. */
    fun nativeName(code: String): String? = when (code.lowercase()) {
        "en", "en-us", "en-gb" -> "English"
        "th", "th-th" -> "ไทย"
        "es", "es-es" -> "Español"
        "zh", "zh-cn", "zh-hans", "zh-sg" -> "简体中文"
        "ar", "ar-sa" -> "العربية"
        "hi", "hi-in" -> "हिन्दी"
        "ru", "ru-ru" -> "Русский"
        "el", "el-gr" -> "Ελληνικά"
        "fr", "fr-fr" -> "Français"
        "de", "de-de" -> "Deutsch"
        "pt", "pt-br", "pt-pt" -> "Português"
        "it", "it-it" -> "Italiano"
        "ja", "ja-jp" -> "日本語"
        "ko", "ko-kr" -> "한국어"
        "vi", "vi-vn" -> "Tiếng Việt"
        "id", "id-id", "in" -> "Bahasa Indonesia"
        "ms", "ms-my" -> "Bahasa Melayu"
        "tr", "tr-tr" -> "Türkçe"
        "nl", "nl-nl" -> "Nederlands"
        "pl", "pl-pl" -> "Polski"
        "sv", "sv-se" -> "Svenska"
        "uk", "uk-ua" -> "Українська"
        "fa", "fa-ir" -> "فارسی"
        "he", "he-il", "iw" -> "עברית"
        "bn", "bn-bd" -> "বাংলা"
        "ur", "ur-pk" -> "اردو"
        "tl", "fil" -> "Filipino"
        else -> null
    }

    /** Languages offered by the picker, in a stable order. */
    val choices: List<String> = listOf(
        "en", "th", "es", "zh", "ar", "hi", "ru", "el",
        "fr", "de", "pt", "it", "ja", "ko", "vi", "id",
        "ms", "tr", "nl", "pl", "sv", "uk", "fa", "he",
        "bn", "ur", "tl",
    )
}
