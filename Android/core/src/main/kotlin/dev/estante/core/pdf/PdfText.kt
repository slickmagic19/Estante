package dev.estante.core.pdf

import dev.estante.core.text.Paragraph
import dev.estante.core.text.ParagraphStyle
import kotlin.math.abs
import kotlin.math.hypot

/** A run of text the content stream drew, in page coordinates. */
data class TextRun(
    val x: Float,
    val y: Float,
    val size: Float,
    val text: String,
    val width: Float,
    /** Which font drew this run: a style change across a gap means a word space. */
    val fontId: Int = 0,
)

/**
 * Reads the text out of a page's content stream.
 *
 * A page is a list of drawing operations. The ones that matter for reading are
 * `Tj`/`TJ` and the operators that place them (`Td`, `TD`, `Tm`, `T*`), so this
 * tracks the text matrix, decodes each string through its font, and records where
 * every run landed. Turning those runs back into lines and paragraphs is
 * [PdfLayout]'s job.
 */
class PdfTextInterpreter(private val document: PdfDocument) {

    private val fontCache = HashMap<PdfObject.Dict, PdfFont>()
    private val runs = mutableListOf<TextRun>()
    private var mappedCharacters = 0

    /** How many characters the page actually produced, after font decoding. */
    val characters: Int get() = mappedCharacters

    fun readPage(page: PdfObject.Dict): List<TextRun> {
        runs.clear()
        mappedCharacters = 0
        val resources = document.resolveDict(page["Resources"])
        val content = document.pageContent(page)
        if (content.isNotEmpty()) interpret(content, resources, depth = 0)
        return runs.toList()
    }

    private fun interpret(content: ByteArray, resources: PdfObject.Dict?, depth: Int) {
        if (depth > MAX_FORM_DEPTH) return
        val outerContent = currentContent
        currentContent = content
        val lexer = PdfLexer(content)
        val operands = mutableListOf<PdfObject>()

        var matrix = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var lineMatrix = matrix.copyOf()
        var ctm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        val ctmStack = ArrayDeque<FloatArray>()
        var font: PdfFont? = null
        var fontSize = 12f
        var leading = 0f
        var horizontalScale = 1f
        var charSpacing = 0f
        var wordSpacing = 0f

        fun setMatrix(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) {
            matrix = floatArrayOf(a, b, c, d, e, f)
        }

        fun moveLine(tx: Float, ty: Float) {
            // Tlm = translate(tx, ty) × Tlm
            val e = lineMatrix[4] + tx * lineMatrix[0] + ty * lineMatrix[2]
            val f = lineMatrix[5] + tx * lineMatrix[1] + ty * lineMatrix[3]
            lineMatrix = floatArrayOf(lineMatrix[0], lineMatrix[1], lineMatrix[2], lineMatrix[3], e, f)
            matrix = lineMatrix.copyOf()
        }

        fun scaleOf(m: FloatArray): Float {
            val horizontal = hypot(m[0].toDouble(), m[1].toDouble()).toFloat()
            val vertical = hypot(m[2].toDouble(), m[3].toDouble()).toFloat()
            return (horizontal + vertical) / 2f
        }

        // Concatenation in PDF order: m is applied first, then the CTM.
        fun concatenate(m: FloatArray, ctm: FloatArray): FloatArray = floatArrayOf(
            m[0] * ctm[0] + m[1] * ctm[2],
            m[0] * ctm[1] + m[1] * ctm[3],
            m[2] * ctm[0] + m[3] * ctm[2],
            m[2] * ctm[1] + m[3] * ctm[3],
            m[4] * ctm[0] + m[5] * ctm[2] + ctm[4],
            m[4] * ctm[1] + m[5] * ctm[3] + ctm[5],
        )

        fun show(bytes: ByteArray) {
            val activeFont = font ?: return
            val (text, advance) = activeFont.decode(bytes)
            // Where the glyphs land on the page: the text matrix through the CTM,
            // so a page that flips or scales its coordinate system still yields
            // page coordinates that increase upwards.
            val placed = concatenate(matrix, ctm)
            val scale = scaleOf(placed)
            val textScale = scaleOf(matrix)
            if (text.isNotEmpty()) {
                mappedCharacters += text.count { !it.isWhitespace() }
                val width = advance / 1000f * fontSize * horizontalScale * scale
                runs += TextRun(
                    x = placed[4],
                    y = placed[5],
                    size = (fontSize * scale).coerceAtLeast(0.5f),
                    text = text,
                    width = width,
                    fontId = activeFont.id,
                )
            } else if (bytes.isNotEmpty()) {
                // A run whose codes map to nothing still moves the pen.
                val width = advance / 1000f * fontSize * horizontalScale * textScale
                if (width > 0f) {
                    matrix[4] += width
                }
                return
            }
            matrix[4] += advance / 1000f * fontSize * horizontalScale * textScale
        }

        fun showArray(items: List<PdfObject>) {
            for (item in items) {
                when (item) {
                    is PdfObject.Str -> show(item.bytes)
                    is PdfObject.Num -> {
                        // A number moves the pen: a large negative move is a space.
                        val shift = -item.value.toFloat() / 1000f * fontSize * horizontalScale * scaleOf(matrix)
                        val gapThreshold = 0.16f * fontSize * scaleOf(matrix)
                        if (shift > gapThreshold) {
                            runs.lastOrNull()?.let { last ->
                                if (!last.text.endsWith(" ") && last.text.isNotEmpty()) {
                                    runs[runs.size - 1] = last.copy(text = last.text + " ", width = last.width + shift)
                                }
                            }
                            matrix[4] += shift
                        } else {
                            if (abs(shift) > 0.01f && shift < -gapThreshold) {
                                runs.lastOrNull()?.let { last ->
                                    if (!last.text.endsWith(" ") && last.text.isNotEmpty()) {
                                        runs[runs.size - 1] = last.copy(text = last.text + " ")
                                    }
                                }
                            }
                            matrix[4] += shift
                        }
                    }
                    else -> Unit
                }
            }
        }

        while (true) {
            val byte = nextToken(lexer, operands) ?: break
            when (byte) {
                "BT" -> {
                    matrix = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
                    lineMatrix = matrix.copyOf()
                }
                "ET" -> Unit
                "Tf" -> {
                    val name = (operands.getOrNull(0) as? PdfObject.Name)?.value
                    fontSize = (operands.getOrNull(1) as? PdfObject.Num)?.value?.toFloat() ?: fontSize
                    font = name?.let { fontNamed(it, resources) }
                }
                "Td" -> {
                    val tx = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    val ty = (operands.getOrNull(1) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    moveLine(tx, ty)
                }
                "TD" -> {
                    val tx = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    val ty = (operands.getOrNull(1) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    leading = -ty
                    moveLine(tx, ty)
                }
                "Tm" -> {
                    val values = FloatArray(6) { index ->
                        (operands.getOrNull(index) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    }
                    setMatrix(values[0], values[1], values[2], values[3], values[4], values[5])
                    lineMatrix = matrix.copyOf()
                }
                "T*" -> moveLine(0f, -leading)
                "TL" -> leading = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: leading
                "Tc" -> charSpacing = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                "Tw" -> wordSpacing = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                "Tz" -> horizontalScale = ((operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: 100f) / 100f
                "Tj" -> (operands.getOrNull(0) as? PdfObject.Str)?.let { show(it.bytes) }
                "TJ" -> (operands.getOrNull(0) as? PdfObject.ArrayObj)?.let { showArray(it.items) }
                "'" -> {
                    moveLine(0f, -leading)
                    (operands.getOrNull(0) as? PdfObject.Str)?.let { show(it.bytes) }
                }
                "\"" -> {
                    wordSpacing = (operands.getOrNull(0) as? PdfObject.Num)?.value?.toFloat() ?: wordSpacing
                    charSpacing = (operands.getOrNull(1) as? PdfObject.Num)?.value?.toFloat() ?: charSpacing
                    moveLine(0f, -leading)
                    (operands.getOrNull(2) as? PdfObject.Str)?.let { show(it.bytes) }
                }
                "q" -> ctmStack.addLast(ctm.copyOf())
                "Q" -> ctm = ctmStack.removeLastOrNull() ?: ctm
                "cm" -> {
                    val values = FloatArray(6) { index ->
                        (operands.getOrNull(index) as? PdfObject.Num)?.value?.toFloat() ?: 0f
                    }
                    val a = values[0]
                    val b = values[1]
                    val c = values[2]
                    val d = values[3]
                    ctm = floatArrayOf(
                        a * ctm[0] + b * ctm[2],
                        a * ctm[1] + b * ctm[3],
                        c * ctm[0] + d * ctm[2],
                        c * ctm[1] + d * ctm[3],
                        values[4] * ctm[0] + values[5] * ctm[2] + ctm[4],
                        values[4] * ctm[1] + values[5] * ctm[3] + ctm[5],
                    )
                }
                "Do" -> {
                    val name = (operands.getOrNull(0) as? PdfObject.Name)?.value
                    if (name != null) {
                        val xObjects = document.resolveDict(resources?.get("XObject"))
                        val form = document.resolveStream(xObjects?.get(name))
                        val subtype = form?.dict?.name("Subtype")
                        if (form != null && subtype == "Form") {
                            val formResources = document.resolveDict(form.dict["Resources"]) ?: resources
                            val bytes = try {
                                PdfFilters.decode(form, document::resolve)
                            } catch (_: Exception) {
                                ByteArray(0)
                            }
                            if (bytes.isNotEmpty()) interpret(bytes, formResources, depth + 1)
                        }
                    }
                }
                else -> Unit
            }
            operands.clear()
        }
        currentContent = outerContent
    }

    private fun fontNamed(name: String, resources: PdfObject.Dict?): PdfFont? {
        val fonts = document.resolveDict(resources?.get("Font")) ?: return null
        val dict = document.resolveDict(fonts[name]) ?: return null
        return fontCache.getOrPut(dict) { PdfFont.from(dict, document) }
    }

    /** Read the next operator name, collecting any operands that precede it. */
    private fun nextToken(lexer: PdfLexer, operands: MutableList<PdfObject>): String? {
        while (lexer.hasMore) {
            lexer.skipWhitespace()
            if (!lexer.hasMore) return null
            val byte = lexer.peekByte()
            val isObjectStart = when (byte) {
                '/'.code, '('.code, '<'.code, '['.code -> true
                '-'.code, '+'.code, '.'.code -> true
                else -> byte in '0'.code..'9'.code
            }
            if (isObjectStart) {
                val value = lexer.nextObject()
                if (value != null) operands += value
                continue
            }
            // Otherwise the token is a keyword: an operator, or a boolean literal.
            val start = lexer.position
            while (lexer.hasMore) {
                val current = lexer.peekByte()
                if (current == 0x20 || current == 0x0A || current == 0x0D || current == 0x09 ||
                    current == '['.code || current == ']'.code || current == '<'.code ||
                    current == '>'.code || current == '/'.code || current == '('.code ||
                    current == ')'.code || current == '%'.code
                ) {
                    break
                }
                lexer.position++
            }
            if (lexer.position == start) {
                lexer.position++
                continue
            }
            val text = keywordAt(start, lexer.position)
            when (text) {
                "true", "false", "null" -> {
                    operands += if (text == "true") PdfObject.Bool(true) else PdfObject.Null
                    continue
                }
            }
            return text
        }
        return null
    }

    private fun keywordAt(start: Int, end: Int): String {
        val content = currentContent ?: return ""
        if (start < 0 || end > content.size || start >= end) return ""
        return String(content, start, end - start, Charsets.ISO_8859_1)
    }

    private var currentContent: ByteArray? = null

    companion object {
        private const val MAX_FORM_DEPTH = 4
    }
}

/**
 * Turns positioned text runs into readable paragraphs.
 *
 * Lines are rebuilt by grouping runs that share a baseline, then paragraphs by
 * the gaps between those lines: a gap no larger than ordinary leading continues
 * the paragraph, a larger one starts a new one. A line ending in a hyphen joins
 * the next without a space, since the break is typography, not language.
 */
object PdfLayout {

    fun paragraphs(runs: List<TextRun>): List<Paragraph> {
        val lines = lines(runs)
        if (lines.isEmpty()) return emptyList()

        val paragraphs = mutableListOf<Paragraph>()
        var current = StringBuilder()
        var previous: Line? = null

        fun flush() {
            val text = current.toString().trim()
            current = StringBuilder()
            if (text.isEmpty()) return
            paragraphs += Paragraph(text, styleFor(text))
        }

        for (line in lines) {
            val last = previous
            if (last == null) {
                current.append(line.text)
            } else {
                val lineHeight = maxOf(last.size, line.size)
                val gap = last.top - line.top
                val newParagraph = gap > lineHeight * 1.7f ||
                    (last.text.endsWith(".") && gap > lineHeight * 1.25f && line.text.firstOrNull()?.isUpperCase() == true)
                when {
                    newParagraph -> {
                        flush()
                        current.append(line.text)
                    }
                    last.text.endsWith("-") -> {
                        // Hyphenated across the line break: join the two halves.
                        current.setLength(current.length - 1)
                        current.append(line.text)
                    }
                    else -> {
                        current.append(' ').append(line.text)
                    }
                }
            }
            previous = line
        }
        flush()
        return paragraphs
    }

    private fun styleFor(text: String): ParagraphStyle = when {
        text.length < 80 && text.endsWith(":") -> ParagraphStyle.Heading
        text.startsWith(">") -> ParagraphStyle.Quote
        else -> ParagraphStyle.Body
    }

    private data class Line(val text: String, val top: Float, val size: Float)

    private fun lines(runs: List<TextRun>): List<Line> {
        if (runs.isEmpty()) return emptyList()
        val ordered = runs.sortedWith(compareByDescending<TextRun> { it.y }.thenBy { it.x })
        val buckets = mutableListOf<MutableList<TextRun>>()
        for (run in ordered) {
            val bucket = buckets.lastOrNull()
            val reference = bucket?.firstOrNull()
            if (bucket != null && reference != null &&
                abs(reference.y - run.y) <= maxOf(reference.size, run.size) * 0.5f
            ) {
                bucket += run
            } else {
                buckets += mutableListOf(run)
            }
        }

        return buckets.mapNotNull { bucket ->
            val sorted = bucket.sortedBy { it.x }
            val builder = StringBuilder()
            var endX = Float.NEGATIVE_INFINITY
            var previous: TextRun? = null
            var size = sorted.first().size
            for (run in sorted) {
                val last = previous
                if (last != null && needsSpace(last, endX, run)) builder.append(' ')
                builder.append(run.text)
                endX = run.x + run.width
                previous = run
                size = maxOf(size, run.size)
            }
            val text = builder.toString().trim()
            if (text.isEmpty()) null else Line(text, sorted.first().y, size)
        }
    }

    /** Opening marks never take a space after them. */
    private const val OPENERS = "([{<‘“‹«"

    /** Closing marks never take a space before them. */
    private const val CLOSERS = ")]}>’”›».…,;:!?"

    /**
     * Whether the gap between two runs on one line is a word space.
     *
     * A space is roughly a quarter of the font size, so anything wider is one;
     * anything narrower is kerning or a word broken into several runs. Runs
     * around punctuation need more room before a space is claimed, which keeps
     * `[35]` and `word,` from gaining stray spaces.
     */
    private fun needsSpace(previous: TextRun, endX: Float, next: TextRun): Boolean {
        val left = previous.text.lastOrNull() ?: return false
        val right = next.text.firstOrNull() ?: return false
        if (left.isWhitespace() || right.isWhitespace()) return false
        val em = maxOf(previous.size, next.size)
        val gap = next.x - endX
        if (gap <= 0f) return false
        val threshold = when {
            left in OPENERS || right in CLOSERS -> em * 0.45f
            // A change of font at a wider-than-kerning gap means a new word:
            // "of N" and "state h" are set as two runs with almost no gap.
            previous.fontId != next.fontId -> em * 0.05f
            else -> em * 0.17f
        }
        return gap > threshold
    }
}
