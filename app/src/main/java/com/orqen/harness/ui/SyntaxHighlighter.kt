package com.orqen.harness.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Small, dependency-free syntax highlighter for the file viewer (#79). It is line based with
 * block-comment state carried between lines, which is enough for readable colours in the common
 * languages people open on a phone without pulling in a full editor library.
 */
internal enum class CodeLanguage {
    C_LIKE, PYTHON, SHELL, JSON, MARKUP, CSS, YAML, MARKDOWN, PLAIN;

    companion object {
        fun fromFileName(name: String): CodeLanguage {
            val lower = name.lowercase()
            if (lower == "dockerfile" || lower == "makefile" || lower.endsWith(".env")) return SHELL
            return when (lower.substringAfterLast('.', "")) {
                "kt", "kts", "java", "js", "jsx", "mjs", "cjs", "ts", "tsx", "c", "h", "cc", "cpp", "hpp",
                "cs", "go", "rs", "swift", "dart", "scala", "groovy", "gradle", "php" -> C_LIKE
                "py", "pyw" -> PYTHON
                "sh", "bash", "zsh", "fish", "toml", "ini", "conf", "properties", "rb", "r" -> SHELL
                "json", "jsonc" -> JSON
                "xml", "html", "htm", "svg", "vue" -> MARKUP
                "css", "scss", "less" -> CSS
                "yml", "yaml" -> YAML
                "md", "markdown", "mdx" -> MARKDOWN
                else -> PLAIN
            }
        }
    }
}

internal data class CodePalette(
    val keyword: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val type: Color,
    val function: Color,
    val annotation: Color,
    val property: Color,
) {
    companion object {
        val Dark = CodePalette(
            keyword = Color(0xFFFF7B72),
            string = Color(0xFFA5D6FF),
            comment = Color(0xFF8B949E),
            number = Color(0xFF79C0FF),
            type = Color(0xFFFFA657),
            function = Color(0xFFD2A8FF),
            annotation = Color(0xFFFFA657),
            property = Color(0xFF7EE787),
        )
        val Light = CodePalette(
            keyword = Color(0xFFCF222E),
            string = Color(0xFF0A3069),
            comment = Color(0xFF6E7781),
            number = Color(0xFF0550AE),
            type = Color(0xFF953800),
            function = Color(0xFF8250DF),
            annotation = Color(0xFF953800),
            property = Color(0xFF116329),
        )
    }
}

private val C_LIKE_KEYWORDS = setOf(
    "abstract", "actual", "as", "async", "await", "break", "case", "catch", "class", "const", "constructor",
    "continue", "companion", "data", "debugger", "default", "defer", "delete", "do", "else", "enum", "expect",
    "export", "extends", "extern", "false", "final", "finally", "fn", "for", "fun", "func", "function", "go",
    "if", "impl", "implements", "import", "in", "inline", "instanceof", "interface", "internal", "is", "let",
    "lateinit", "match", "mod", "mut", "namespace", "new", "null", "nil", "object", "open", "operator",
    "override", "package", "private", "protected", "pub", "public", "readonly", "return", "sealed", "self",
    "static", "struct", "super", "suspend", "switch", "this", "throw", "throws", "trait", "true", "try",
    "type", "typeof", "undefined", "use", "val", "var", "void", "when", "where", "while", "yield",
    "int", "long", "short", "byte", "char", "float", "double", "boolean", "bool", "string", "unsigned",
)

private val PYTHON_KEYWORDS = setOf(
    "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else",
    "except", "False", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "None",
    "nonlocal", "not", "or", "pass", "raise", "return", "self", "True", "try", "while", "with", "yield",
)

private val SHELL_KEYWORDS = setOf(
    "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in",
    "function", "return", "export", "local", "readonly", "set", "unset", "echo", "cd", "source", "exit",
    "true", "false", "def", "end", "class", "module", "require",
)

private val JSON_KEYWORDS = setOf("true", "false", "null")
private val YAML_KEYWORDS = setOf("true", "false", "null", "yes", "no", "on", "off")

internal const val MAX_HIGHLIGHTED_LINES = 6_000

/** Highlights every line; returns null when the file is too long to colour cheaply. */
internal fun highlightCode(lines: List<String>, language: CodeLanguage, palette: CodePalette): List<AnnotatedString>? {
    if (language == CodeLanguage.PLAIN || lines.size > MAX_HIGHLIGHTED_LINES) return null
    var inBlockComment = false
    return lines.map { line ->
        val (styled, stillInComment) = highlightLine(line, language, palette, inBlockComment)
        inBlockComment = stillInComment
        styled
    }
}

internal fun highlightLine(
    line: String,
    language: CodeLanguage,
    palette: CodePalette,
    startsInBlockComment: Boolean = false,
): Pair<AnnotatedString, Boolean> {
    if (line.length > 2_000) return AnnotatedString(line) to startsInBlockComment
    // Markdown is not tokenised like code: headings, quotes and inline emphasis are the whole
    // grammar, so it gets its own line scanner. `startsInBlockComment` carries the fenced-code
    // state between lines, which is the only state markdown needs.
    if (language == CodeLanguage.MARKDOWN) {
        return highlightMarkdownLine(line, palette, startsInBlockComment)
    }
    var inBlock = startsInBlockComment
    val blockOpen = when (language) {
        CodeLanguage.C_LIKE, CodeLanguage.CSS -> "/*"
        CodeLanguage.MARKUP -> "<!--"
        else -> null
    }
    val blockClose = when (language) {
        CodeLanguage.MARKUP -> "-->"
        else -> "*/"
    }
    val lineComments = when (language) {
        CodeLanguage.C_LIKE -> listOf("//")
        CodeLanguage.PYTHON, CodeLanguage.SHELL, CodeLanguage.YAML -> listOf("#")
        CodeLanguage.JSON -> listOf("//")
        else -> emptyList()
    }
    val keywords = when (language) {
        CodeLanguage.C_LIKE -> C_LIKE_KEYWORDS
        CodeLanguage.PYTHON -> PYTHON_KEYWORDS
        CodeLanguage.SHELL -> SHELL_KEYWORDS
        CodeLanguage.JSON -> JSON_KEYWORDS
        CodeLanguage.YAML -> YAML_KEYWORDS
        else -> emptySet()
    }
    val styled = buildAnnotatedString {
        var i = 0
        fun styled(text: String, style: SpanStyle) {
            pushStyle(style); append(text); pop()
        }
        val commentStyle = SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)
        // YAML: colour the key of "key: value".
        if (language == CodeLanguage.YAML && !inBlock) {
            val key = Regex("^(\\s*-?\\s*)([A-Za-z0-9_.\\-\"']+)(\\s*:)(\\s|$)").find(line)
            if (key != null && !line.trimStart().startsWith("#")) {
                append(key.groupValues[1])
                styled(key.groupValues[2], SpanStyle(color = palette.property))
                append(key.groupValues[3])
                i = key.groupValues[1].length + key.groupValues[2].length + key.groupValues[3].length
            }
        }
        while (i < line.length) {
            if (inBlock) {
                val end = line.indexOf(blockClose, i)
                if (end < 0) {
                    styled(line.substring(i), commentStyle)
                    i = line.length
                } else {
                    styled(line.substring(i, end + blockClose.length), commentStyle)
                    i = end + blockClose.length
                    inBlock = false
                }
                continue
            }
            if (blockOpen != null && line.startsWith(blockOpen, i)) {
                inBlock = true
                continue
            }
            val lineComment = lineComments.firstOrNull { line.startsWith(it, i) }
            if (lineComment != null && (lineComment != "#" || i == 0 || line[i - 1].isWhitespace())) {
                styled(line.substring(i), commentStyle)
                break
            }
            val c = line[i]
            if (language == CodeLanguage.MARKUP && c == '<') {
                val tag = Regex("^</?[A-Za-z][A-Za-z0-9:_.-]*").find(line.substring(i))
                if (tag != null) {
                    append(tag.value.takeWhile { it == '<' || it == '/' })
                    styled(tag.value.trimStart('<', '/'), SpanStyle(color = palette.keyword))
                    i += tag.value.length
                    continue
                }
            }
            if (language == CodeLanguage.MARKUP && (c.isLetter() || c == '-' || c == ':')) {
                val attr = Regex("^[A-Za-z_:][A-Za-z0-9_:.-]*(?==)").find(line.substring(i))
                if (attr != null) {
                    styled(attr.value, SpanStyle(color = palette.property))
                    i += attr.value.length
                    continue
                }
            }
            if (c == '"' || c == '\'' || (c == '`' && language == CodeLanguage.C_LIKE)) {
                if (language == CodeLanguage.MARKUP && c == '\'' && !line.substring(0, i).trimEnd().endsWith("=")) {
                    append(c); i++; continue
                }
                var end = i + 1
                while (end < line.length && line[end] != c) {
                    if (line[end] == '\\') end++
                    end++
                }
                end = minOf(end + 1, line.length)
                val literal = line.substring(i, end)
                val isJsonKey = language == CodeLanguage.JSON &&
                    line.substring(end).trimStart().startsWith(":")
                styled(literal, SpanStyle(color = if (isJsonKey) palette.property else palette.string))
                i = end
                continue
            }
            if (c.isDigit() && (i == 0 || !line[i - 1].isLetterOrDigit() && line[i - 1] != '_')) {
                var end = i
                while (end < line.length && (line[end].isLetterOrDigit() || line[end] == '.' || line[end] == '_')) end++
                styled(line.substring(i, end), SpanStyle(color = palette.number))
                i = end
                continue
            }
            if (c == '@' && language != CodeLanguage.CSS && i + 1 < line.length && line[i + 1].isLetter()) {
                var end = i + 1
                while (end < line.length && (line[end].isLetterOrDigit() || line[end] == '_' || line[end] == '.')) end++
                styled(line.substring(i, end), SpanStyle(color = palette.annotation))
                i = end
                continue
            }
            if (c.isLetter() || c == '_' || (c == '$' && language == CodeLanguage.SHELL)) {
                var end = i + 1
                while (end < line.length && (line[end].isLetterOrDigit() || line[end] == '_' || (c == '$' && line[end] == '{'))) end++
                val word = line.substring(i, end)
                val next = line.substring(end).trimStart().firstOrNull()
                val color = when {
                    c == '$' -> palette.property
                    word in keywords -> palette.keyword
                    language == CodeLanguage.CSS && next == ':' -> palette.property
                    language == CodeLanguage.C_LIKE || language == CodeLanguage.PYTHON -> when {
                        next == '(' -> palette.function
                        word.first().isUpperCase() && word.any(Char::isLowerCase) -> palette.type
                        else -> null
                    }
                    else -> null
                }
                if (color != null) styled(word, SpanStyle(color = color)) else append(word)
                i = end
                continue
            }
            append(c)
            i++
        }
    }
    return styled to inBlock
}

/** Colours code in the editor without changing its text, so cursor offsets map one to one. */
internal fun codeHighlightTransformation(
    language: CodeLanguage,
    palette: CodePalette,
): androidx.compose.ui.text.input.VisualTransformation {
    if (language == CodeLanguage.PLAIN) return androidx.compose.ui.text.input.VisualTransformation.None
    return androidx.compose.ui.text.input.VisualTransformation { text ->
        val lines = text.text.split('\n')
        val highlighted = if (lines.size <= MAX_EDITOR_HIGHLIGHTED_LINES) {
            runCatching { highlightCode(lines, language, palette) }.getOrNull()
        } else {
            null
        }
        val result = if (highlighted == null) {
            text
        } else {
            buildAnnotatedString {
                highlighted.forEachIndexed { index, line ->
                    if (index > 0) append('\n')
                    append(line)
                }
            }
        }
        androidx.compose.ui.text.input.TransformedText(result, androidx.compose.ui.text.input.OffsetMapping.Identity)
    }
}

/** Re-highlighting runs on every keystroke, so keep it to files that stay responsive. */
internal const val MAX_EDITOR_HIGHLIGHTED_LINES = 1_500

private val MARKDOWN_HEADING = Regex("^\\s{0,3}(#{1,6})(\\s.*)?$")
private val MARKDOWN_RULE = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
private val MARKDOWN_LIST = Regex("^(\\s*)([-*+]|\\d{1,9}[.)])(\\s+)")
private val MARKDOWN_FENCE = Regex("^\\s{0,3}(```|~~~)")

/**
 * Colours one markdown source line the way the document reads.
 *
 * Every character is emitted, including the syntax markers, so the editor's cursor offsets stay
 * one to one with the text and the read view and the editable view show the same glyphs. The
 * returned flag says whether a fenced code block is still open.
 */
private fun highlightMarkdownLine(
    line: String,
    palette: CodePalette,
    startsInFence: Boolean,
): Pair<AnnotatedString, Boolean> {
    val fence = MARKDOWN_FENCE.containsMatchIn(line)
    if (fence) {
        // ``` and ~~~ open or close a fenced block: the marker line itself is a keyword.
        return AnnotatedString(line, SpanStyle(color = palette.keyword)) to !startsInFence
    }
    if (startsInFence) {
        return AnnotatedString(line, SpanStyle(color = palette.string)) to true
    }
    if (MARKDOWN_HEADING.containsMatchIn(line)) {
        return AnnotatedString(
            line,
            SpanStyle(color = palette.keyword, fontWeight = FontWeight.Bold),
        ) to false
    }
    if (MARKDOWN_RULE.containsMatchIn(line)) {
        return AnnotatedString(line, SpanStyle(color = palette.comment)) to false
    }
    if (line.trimStart().startsWith(">")) {
        return AnnotatedString(
            line,
            SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic),
        ) to false
    }
    val styled = buildAnnotatedString {
        var i = 0
        MARKDOWN_LIST.find(line)?.let { marker ->
            append(marker.groupValues[1])
            pushStyle(SpanStyle(color = palette.property, fontWeight = FontWeight.Bold))
            append(marker.groupValues[2])
            pop()
            append(marker.groupValues[3])
            i = marker.value.length
        }
        while (i < line.length) {
            val c = line[i]
            if (c == '`') {
                val end = line.indexOf('`', i + 1)
                if (end > i) {
                    append('`')
                    pushStyle(SpanStyle(color = palette.string))
                    append(line.substring(i + 1, end))
                    pop()
                    append('`')
                    i = end + 1
                    continue
                }
            }
            if (c == '*' || c == '_') {
                val double = i + 1 < line.length && line[i + 1] == c
                val marker = if (double) "$c$c" else c.toString()
                val from = i + marker.length
                val end = line.indexOf(marker, from)
                // A marker with nothing between the pair, or one that opens onto whitespace, is
                // ordinary text — `a * b` is multiplication, not emphasis.
                if (end > from && !line[from].isWhitespace()) {
                    append(marker)
                    pushStyle(
                        if (double) {
                            SpanStyle(color = palette.type, fontWeight = FontWeight.Bold)
                        } else {
                            SpanStyle(color = palette.function, fontStyle = FontStyle.Italic)
                        },
                    )
                    append(line.substring(from, end))
                    pop()
                    append(marker)
                    i = end + marker.length
                    continue
                }
            }
            if (c == '[') {
                val close = line.indexOf(']', i + 1)
                if (close > i && close + 1 < line.length && line[close + 1] == '(') {
                    val paren = line.indexOf(')', close + 2)
                    if (paren > close) {
                        append('[')
                        pushStyle(SpanStyle(color = palette.function))
                        append(line.substring(i + 1, close))
                        pop()
                        append(']')
                        append('(')
                        pushStyle(SpanStyle(color = palette.comment))
                        append(line.substring(close + 2, paren))
                        pop()
                        append(')')
                        i = paren + 1
                        continue
                    }
                }
            }
            append(c)
            i++
        }
    }
    return styled to false
}
