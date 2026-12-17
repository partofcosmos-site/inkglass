package com.dualplane.inkglass.ai

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Zero-dependency recursive LaTeX-to-Unicode & Markdown rich Spannable renderer
 * for InkGlass AI Studio (v6.7.0).
 *
 * Eliminates malformed raw LaTeX (\frac, \left, \right, \mathbf, \text, \, , _{}^{})
 * and raw Markdown (###, **, *, `, ---, | tables |) in Android TextView cards.
 */
object MathMarkdownFormatter {

    private val SUPERSCRIPTS = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'y' to 'ʸ', 'a' to 'ᵃ',
        'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'f' to 'ᶠ',
        'g' to 'ᵍ', 'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ', 'l' to 'ˡ',
        'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ',
        't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ', 'z' to 'ᶻ'
    )

    private val SUBSCRIPTS = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ',
        'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ',
        'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ',
        'v' to 'ᵥ', 'x' to 'ₓ'
    )

    private val LATEX_SYMBOLS = listOf(
        // Multi-char & longer commands FIRST so shorter prefixes never shadow them
        "\\Longleftrightarrow" to "⟺",
        "\\Longrightarrow" to "⟹",
        "\\Longleftarrow" to "⟸",
        "\\longleftrightarrow" to "⟷",
        "\\longrightarrow" to "⟶",
        "\\longleftarrow" to "⟵",
        "\\Leftrightarrow" to "⇔",
        "\\leftrightarrow" to "↔",
        "\\Rightarrow" to "⇒",
        "\\Leftarrow" to "⇐",
        "\\rightarrow" to "→",
        "\\leftarrow" to "←",
        "\\uparrow" to "↑",
        "\\downarrow" to "↓",
        "\\implies" to "⇒",
        "\\mapsto" to "↦",
        "\\iff" to "⇔",
        "\\to" to "→",
        "\\varepsilon" to "ε",
        "\\vartheta" to "θ",
        "\\varsigma" to "ς",
        "\\varphi" to "φ",
        "\\varrho" to "ρ",
        "\\varpi" to "ϖ",
        "\\Upsilon" to "Υ",
        "\\upsilon" to "υ",
        "\\epsilon" to "ε",
        "\\omicron" to "ο",
        "\\Lambda" to "Λ",
        "\\lambda" to "λ",
        "\\Sigma" to "Σ",
        "\\sigma" to "σ",
        "\\Omega" to "Ω",
        "\\omega" to "ω",
        "\\Gamma" to "Γ",
        "\\gamma" to "γ",
        "\\Delta" to "Δ",
        "\\delta" to "δ",
        "\\Theta" to "Θ",
        "\\theta" to "θ",
        "\\alpha" to "α",
        "\\kappa" to "κ",
        "\\beta" to "β",
        "\\zeta" to "ζ",
        "\\iota" to "ι",
        "\\Phi" to "Φ",
        "\\phi" to "φ",
        "\\Psi" to "Ψ",
        "\\psi" to "ψ",
        "\\chi" to "χ",
        "\\eta" to "η",
        "\\rho" to "ρ",
        "\\tau" to "τ",
        "\\Pi" to "Π",
        "\\pi" to "π",
        "\\Xi" to "Ξ",
        "\\xi" to "ξ",
        "\\mu" to "μ",
        "\\nu" to "ν",
        "\\therefore" to "∴",
        "\\because" to "∵",
        "\\subseteq" to "⊆",
        "\\supseteq" to "⊇",
        "\\subset" to "⊂",
        "\\supset" to "⊃",
        "\\emptyset" to "∅",
        "\\varnothing" to "∅",
        "\\parallel" to "∥",
        "\\triangle" to "△",
        "\\partial" to "∂",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\approx" to "≈",
        "\\propto" to "∝",
        "\\degree" to "°",
        "\\bullet" to "•",
        "\\dagger" to "†",
        "\\otimes" to "⊗",
        "\\oplus" to "⊕",
        "\\notin" to "∉",
        "\\equiv" to "≡",
        "\\simeq" to "≃",
        "\\infty" to "∞",
        "\\nabla" to "∇",
        "\\times" to "×",
        "\\cdots" to "⋯",
        "\\ldots" to "…",
        "\\vdots" to "⋮",
        "\\ddots" to "⋱",
        "\\angle" to "∠",
        "\\iiint" to "∭",
        "\\iint" to "∬",
        "\\oint" to "∮",
        "\\prod" to "∏",
        "\\cdot" to "·",
        "\\dots" to "…",
        "\\cong" to "≅",
        "\\perp" to "⊥",
        "\\hbar" to "ℏ",
        "\\star" to "⋆",
        "\\circ" to "°",
        "\\land" to "∧",
        "\\geq" to "≥",
        "\\leq" to "≤",
        "\\neq" to "≠",
        "\\div" to "÷",
        "\\sim" to "~",
        "\\int" to "∫",
        "\\sum" to "∑",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\neg" to "¬",
        "\\lor" to "∨",
        "\\ell" to "ℓ",
        "\\ast" to "∗",
        "\\pm" to "±",
        "\\mp" to "∓",
        "\\ge" to "≥",
        "\\le" to "≤",
        "\\ne" to "≠",
        "\\in" to "∈",
        "\\Re" to "Re",
        "\\Im" to "Im"
    )

    private val PLAIN_FUNC_REGEX = Regex(
        """\\(arcsin|arccos|arctan|sinh|cosh|tanh|coth|sin|cos|tan|cot|sec|csc|ln|log|exp|lim|max|min|sup|inf|det|gcd|lcm|mod|bmod|pmod|deg|arg|ker|dim|hom|Pr)\b"""
    )

    private val ENV_TAG_REGEX = Regex(
        """\\(?:begin|end)\{(?:aligned|align\*?|equation\*?|gather\*?|split|cases|array|matrix|pmatrix|bmatrix|vmatrix|Bmatrix|Vmatrix|eqnarray\*?)\}(?:\[[^\]]*\])?(?:\{[^}]*\})?"""
    )

    private val NOISE_CMD_REGEX = Regex(
        """\\(?:left|right|bigl|bigr|Bigl|Bigr|biggl|biggr|Biggl|Biggr|big|Big|bigg|Bigg|displaystyle|textstyle|scriptstyle|qquad|quad|enspace|thinspace|hspace\{[^}]*\}|vspace\{[^}]*\}|phantom\{[^}]*\}|notag|nonumber|limits|nolimits)\b"""
    )

    private val SHORT_SPACE_REGEX = Regex("""\\[,;:! ]""")

    /**
     * Converts LaTeX math expressions into clean, readable Unicode math.
     */
    fun latexToUnicode(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")

        // Strip display & inline math delimiters
        s = s.replace("\\[", "")
            .replace("\\]", "")
            .replace("\\(", "")
            .replace("\\)", "")
            .replace("$$", "")
            .replace("$", "")

        // Strip LaTeX environments & convert \\ to newline
        s = ENV_TAG_REGEX.replace(s, "")
        s = s.replace("\\\\", "\n")

        // Strip sizing/spacing noise
        s = NOISE_CMD_REGEX.replace(s, "")
        s = SHORT_SPACE_REGEX.replace(s, " ")

        // Strip \left. or \right. invisible delimiters
        s = s.replace("\\left.", "").replace("\\right.", "")

        // Recursively expand structured brace commands (\frac, \sqrt, \text, \mathbf, \vec, \boxed, etc.)
        s = expandStructuredCommands(s)

        // Plain math functions (\sin -> sin, \ln -> ln, etc.)
        s = PLAIN_FUNC_REGEX.replace(s) { it.groupValues[1] }

        // Special degree exponents before general superscripts
        s = s.replace("^{\\circ}", "°")
            .replace("^\\circ", "°")
            .replace("^{°}", "°")
            .replace("^°", "°")

        // Replace LaTeX symbols (ensure command boundary so \in doesn't eat \infty or \int)
        for ((cmd, uni) in LATEX_SYMBOLS) {
            val escaped = Regex.escape(cmd)
            s = Regex("""$escaped(?![a-zA-Z])""").replace(s, uni)
        }

        // Convert ^{...}, ^x, _{...}, _x into Unicode superscripts/subscripts
        s = convertScripts(s)

        // Escaped literal punctuation
        s = s.replace("\\%", "%")
            .replace("\\$", "$")
            .replace("\\&", "&")
            .replace("\\#", "#")
            .replace("\\_", "_")
            .replace("\\{", "{")
            .replace("\\}", "}")
            .replace(" & ", " ")
            .replace("&=", "=")

        // Remove leftover empty or grouping braces around simple tokens (e.g. {x} -> x)
        s = stripGroupingBraces(s)

        // Normalize excessive horizontal whitespace without touching newlines
        s = s.lines().joinToString("\n") { line ->
            line.replace(Regex("[ \\t]{2,}"), " ").trimEnd()
        }
        s = s.replace(Regex("\n{3,}"), "\n\n")
        return s
    }

    private fun extractBraced(s: String, startIndex: Int): Pair<String, Int>? {
        var i = startIndex
        while (i < s.length && s[i] == ' ') i++
        if (i >= s.length) return null
        if (s[i] != '{') {
            // Single character fallback (e.g. \frac12 or \sqrt x)
            return s[i].toString() to (i + 1)
        }
        var depth = 0
        val startContent = i + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                i += 2
                continue
            }
            if (c == '{') depth++
            else if (c == '}') {
                depth--
                if (depth == 0) {
                    return s.substring(startContent, i) to (i + 1)
                }
            }
            i++
        }
        // Unclosed brace during live streaming: gracefully return what we have so far
        return s.substring(startContent) to s.length
    }

    private fun isSimpleAtom(expr: String): Boolean {
        val t = expr.trim()
        if (t.isEmpty()) return true
        if (t.length <= 2 && !t.contains(' ')) return true
        return Regex("""^[a-zA-Z0-9α-ωΑ-Ωπθ⁰¹²³⁴⁵⁶⁷⁸⁹₀₁₂₃₄₅₆₇₈₉.+\-]+$""").matches(t) &&
            !t.drop(1).any { it == '+' || it == '-' }
    }

    private fun expandStructuredCommands(input: String, depth: Int = 0): String {
        if (depth > 8 || !input.contains('\\')) return input
        val out = StringBuilder(input.length)
        var i = 0
        val n = input.length

        while (i < n) {
            if (input[i] != '\\') {
                out.append(input[i++])
                continue
            }
            // Read command name
            var j = i + 1
            while (j < n && input[j].isLetter()) j++
            val cmd = input.substring(i + 1, j)
            when (cmd) {
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    val numRes = extractBraced(input, j)
                    val denRes = if (numRes != null) extractBraced(input, numRes.second) else null
                    if (numRes != null && denRes != null) {
                        val num = expandStructuredCommands(numRes.first, depth + 1).trim()
                        val den = expandStructuredCommands(denRes.first, depth + 1).trim()
                        val numStr = if (isSimpleAtom(num)) num else "($num)"
                        val denStr = if (isSimpleAtom(den)) den else "($den)"
                        out.append("$numStr/$denStr")
                        i = denRes.second
                    } else {
                        out.append(input[i++])
                    }
                }
                "sqrt" -> {
                    var k = j
                    while (k < n && input[k] == ' ') k++
                    var rootPrefix = ""
                    if (k < n && input[k] == '[') {
                        val closeBracket = input.indexOf(']', k + 1)
                        if (closeBracket > k) {
                            val rootOrder = input.substring(k + 1, closeBracket).trim()
                            rootPrefix = toSuperscriptString(rootOrder) ?: "$rootOrder"
                            k = closeBracket + 1
                        }
                    }
                    val argRes = extractBraced(input, k)
                    if (argRes != null) {
                        val inner = expandStructuredCommands(argRes.first, depth + 1).trim()
                        val body = if (inner.length <= 1) inner else "($inner)"
                        out.append("${rootPrefix}√$body")
                        i = argRes.second
                    } else {
                        out.append("√")
                        i = j
                    }
                }
                "binom", "dbinom", "tbinom" -> {
                    val a = extractBraced(input, j)
                    val b = if (a != null) extractBraced(input, a.second) else null
                    if (a != null && b != null) {
                        val aStr = expandStructuredCommands(a.first, depth + 1).trim()
                        val bStr = expandStructuredCommands(b.first, depth + 1).trim()
                        out.append("C($aStr, $bStr)")
                        i = b.second
                    } else {
                        out.append(input[i++])
                    }
                }
                "boxed" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append("[ $inner ]")
                        i = arg.second
                    } else {
                        out.append(input[i++])
                    }
                }
                "text", "textbf", "textit", "textrm", "textsf", "texttt",
                "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "mathcal", "mathbb", "mathfrak",
                "operatorname", "boldsymbol", "bm", "rm", "bf" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        out.append(expandStructuredCommands(arg.first, depth + 1))
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "vec", "overrightarrow" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u20D7" else "vec($inner)")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "hat", "widehat" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u0302" else "$inner^")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "bar", "overline" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u0304" else "bar($inner)")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "tilde", "widetilde" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u0303" else "~$inner")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "dot" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u0307" else "$inner'")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "ddot" -> {
                    val arg = extractBraced(input, j)
                    if (arg != null) {
                        val inner = expandStructuredCommands(arg.first, depth + 1).trim()
                        out.append(if (inner.length == 1) "$inner\u0308" else "$inner''")
                        i = arg.second
                    } else {
                        i = j
                    }
                }
                "color", "textcolor" -> {
                    // \textcolor{red}{text} -> text
                    val colorArg = extractBraced(input, j)
                    if (cmd == "textcolor" && colorArg != null) {
                        val textArg = extractBraced(input, colorArg.second)
                        if (textArg != null) {
                            out.append(expandStructuredCommands(textArg.first, depth + 1))
                            i = textArg.second
                        } else {
                            i = colorArg.second
                        }
                    } else if (colorArg != null) {
                        i = colorArg.second
                    } else {
                        i = j
                    }
                }
                else -> {
                    out.append(input, i, j)
                    i = j
                }
            }
        }
        return out.toString()
    }

    private fun toSuperscriptString(s: String): String? {
        if (s.isEmpty()) return null
        val sb = StringBuilder(s.length)
        for (c in s) {
            if (c == ' ') continue
            val mapped = SUPERSCRIPTS[c] ?: return null
            sb.append(mapped)
        }
        return sb.toString()
    }

    private fun toSubscriptString(s: String): String? {
        if (s.isEmpty()) return null
        val sb = StringBuilder(s.length)
        for (c in s) {
            if (c == ' ') continue
            val mapped = SUBSCRIPTS[c] ?: return null
            sb.append(mapped)
        }
        return sb.toString()
    }

    private fun convertScripts(input: String): String {
        if (!input.contains('^') && !input.contains('_')) return input
        val out = StringBuilder(input.length)
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            if ((c == '^' || c == '_') && i + 1 < n) {
                val isSup = (c == '^')
                if (input[i + 1] == '{') {
                    val braced = extractBraced(input, i + 1)
                    if (braced != null) {
                        val content = braced.first.trim()
                        val converted = if (isSup) toSuperscriptString(content) else toSubscriptString(content)
                        if (converted != null) {
                            out.append(converted)
                        } else {
                            out.append(if (isSup) "^($content)" else "_($content)")
                        }
                        i = braced.second
                        continue
                    }
                } else {
                    val nextChar = input[i + 1]
                    val mapped = if (isSup) SUPERSCRIPTS[nextChar] else SUBSCRIPTS[nextChar]
                    if (mapped != null) {
                        // Avoid converting snake_case identifiers like max_value
                        val prevIsWord = i > 0 && input[i - 1].isLetter()
                        val afterIsWord = i + 2 < n && input[i + 2].isLetter()
                        if (!isSup && prevIsWord && afterIsWord) {
                            out.append(c)
                            i++
                        } else {
                            out.append(mapped)
                            i += 2
                        }
                        continue
                    }
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun stripGroupingBraces(input: String): String {
        // Only strip braces that clearly wrap math atoms (not JSON/code blocks)
        var s = input
        repeat(2) {
            s = Regex("""\{([^{}\n]{1,40})\}""").replace(s) { m ->
                val inner = m.groupValues[1]
                // Keep set notation if it contains comma or colon like {1, 2, 3} or {x : x > 0}
                if (inner.contains(',') || inner.contains(':') || inner.contains('|')) {
                    m.value
                } else {
                    inner
                }
            }
        }
        return s
    }

    /**
     * Renders raw AI Markdown + LaTeX into a cleanly styled Android SpannableStringBuilder.
     */
    fun renderToSpannable(raw: String, preserveRawLatex: Boolean = false): SpannableStringBuilder {
        val ssb = SpannableStringBuilder()
        if (raw.isBlank()) return ssb

        val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        var inCodeBlock = false
        var firstEmitted = false

        for (rawLine in lines) {
            val trimmed = rawLine.trim()

            // Toggle fenced code blocks cleanly without printing ```
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                continue
            }

            if (inCodeBlock) {
                if (firstEmitted) ssb.append("\n")
                firstEmitted = true
                val start = ssb.length
                ssb.append(rawLine)
                val end = ssb.length
                ssb.setSpan(TypefaceSpan("monospace"), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(0xFF7DD3FC.toInt()), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                continue
            }

            // Skip pure horizontal rules (---, ***, ___)
            if (Regex("""^[-*_]{3,}$""").matches(trimmed)) {
                continue
            }

            // Skip Markdown table separator rows (|---|---|)
            if (trimmed.startsWith("|") && Regex("""^[\s|:\-]+$""").matches(trimmed)) {
                continue
            }

            if (firstEmitted) ssb.append("\n")
            firstEmitted = true

            if (trimmed.isEmpty()) {
                continue
            }

            // Format Markdown table rows cleanly for narrow cards: | a | b | -> a  ·  b
            if (trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.count { it == '|' } >= 2) {
                val cells = trimmed.trim('|').split("|").map { cell ->
                    val c = cell.trim()
                    if (preserveRawLatex) c else latexToUnicode(c)
                }
                appendInlineMarkdown(ssb, cells.joinToString("  ·  "), preserveRawLatex)
                continue
            }

            // Headings: #, ##, ###, ####
            val headingMatch = Regex("""^(#{1,4})\s+(.*)$""").find(trimmed)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length
                val headingText = headingMatch.groupValues[2].trim()
                val start = ssb.length
                appendInlineMarkdown(ssb, headingText, preserveRawLatex)
                val end = ssb.length
                val color = if (level <= 2) 0xFF38BDF8.toInt() else 0xFFE9D5FF.toInt()
                val scale = if (level <= 2) 1.09f else 1.04f
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(RelativeSizeSpan(scale), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                continue
            }

            // Bullet points: - item or * item
            val bulletMatch = Regex("""^(\s*)[*\-+]\s+(.*)$""").find(rawLine)
            if (bulletMatch != null) {
                val indent = if (bulletMatch.groupValues[1].length >= 2) "   " else ""
                val content = bulletMatch.groupValues[2]
                val bStart = ssb.length
                ssb.append("$indent• ")
                ssb.setSpan(ForegroundColorSpan(0xFF38BDF8.toInt()), bStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), bStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                appendInlineMarkdown(ssb, content, preserveRawLatex)
                continue
            }

            // Numbered lists: 1. item
            val numMatch = Regex("""^(\s*)(\d+\.)\s+(.*)$""").find(rawLine)
            if (numMatch != null) {
                val indent = if (numMatch.groupValues[1].length >= 2) "   " else ""
                val numTok = numMatch.groupValues[2]
                val content = numMatch.groupValues[3]
                val nStart = ssb.length
                ssb.append("$indent$numTok ")
                ssb.setSpan(ForegroundColorSpan(0xFFA78BFA.toInt()), nStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), nStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                appendInlineMarkdown(ssb, content, preserveRawLatex)
                continue
            }

            // Blockquote: > text
            if (trimmed.startsWith("> ")) {
                val qStart = ssb.length
                ssb.append("│ ")
                ssb.setSpan(ForegroundColorSpan(0xFFA78BFA.toInt()), qStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                appendInlineMarkdown(ssb, trimmed.removePrefix("> ").trim(), preserveRawLatex)
                continue
            }

            // Normal paragraph line
            appendInlineMarkdown(ssb, rawLine, preserveRawLatex)
        }

        // Trim leading/trailing blank lines cleanly
        while (ssb.isNotEmpty() && ssb[0] == '\n') ssb.delete(0, 1)
        while (ssb.isNotEmpty() && ssb[ssb.length - 1] == '\n') ssb.delete(ssb.length - 1, ssb.length)
        return ssb
    }

    private fun appendInlineMarkdown(
        ssb: SpannableStringBuilder,
        line: String,
        preserveRawLatex: Boolean
    ) {
        val processed = if (preserveRawLatex) line else latexToUnicode(line)
        var i = 0
        val n = processed.length

        while (i < n) {
            // Inline code: `code`
            if (processed[i] == '`') {
                val end = processed.indexOf('`', i + 1)
                if (end > i + 1) {
                    val code = processed.substring(i + 1, end)
                    val s = ssb.length
                    ssb.append(" $code ")
                    val e = ssb.length
                    ssb.setSpan(TypefaceSpan("monospace"), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(BackgroundColorSpan(0xFF1E293B.toInt()), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(0xFF7DD3FC.toInt()), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }

            // Bold: **text**
            if (i + 1 < n && processed[i] == '*' && processed[i + 1] == '*') {
                val end = processed.indexOf("**", i + 2)
                if (end > i + 2) {
                    val boldText = processed.substring(i + 2, end)
                    val s = ssb.length
                    ssb.append(boldText)
                    val e = ssb.length
                    ssb.setSpan(StyleSpan(Typeface.BOLD), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(0xFFFFFFFF.toInt()), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                } else {
                    // Unclosed ** during streaming: skip the raw asterisks cleanly
                    i += 2
                    continue
                }
            }

            // Italic: *text* (only when not surrounded by spaces like 2 * 3)
            if (processed[i] == '*' && i + 1 < n && processed[i + 1] != ' ' && processed[i + 1] != '*') {
                val end = processed.indexOf('*', i + 1)
                if (end > i + 1 && processed[end - 1] != ' ') {
                    val italicText = processed.substring(i + 1, end)
                    val s = ssb.length
                    ssb.append(italicText)
                    val e = ssb.length
                    ssb.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }

            ssb.append(processed[i++])
        }
    }

    /**
     * Plain-text formatted version (for clipboard Copy and unit tests).
     */
    fun toReadablePlainText(raw: String, preserveRawLatex: Boolean = false): String {
        if (preserveRawLatex) return raw.trim()
        return renderToSpannable(raw, preserveRawLatex = false).toString()
    }

    /**
     * Natural TTS-ready speech text (no raw LaTeX backslashes or Markdown noise).
     */
    fun toSpeakableText(raw: String): String {
        return latexToUnicode(raw)
            .replace(Regex("""```[\s\S]*?```"""), " code block ")
            .replace(Regex("""[*#`_|]"""), " ")
            .replace("√", " square root of ")
            .replace("π", " pi ")
            .replace("∫", " integral of ")
            .replace("∑", " sum of ")
            .replace("≠", " not equal to ")
            .replace("≤", " less than or equal to ")
            .replace("≥", " greater than or equal to ")
            .replace("≈", " approximately ")
            .replace("∞", " infinity ")
            .replace("→", " gives ")
            .replace("⇒", " therefore ")
            .replace("°", " degrees ")
            .replace("±", " plus or minus ")
            .replace("×", " times ")
            .replace("÷", " divided by ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
