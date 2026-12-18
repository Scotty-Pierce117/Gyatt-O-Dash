package dev.gyattodash.decoder

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Named reasons the pure `.ini` parser refuses a definition. */
enum class IniParseError {
    MISSING_SIGNATURE,
    MISSING_OUTPUT_CHANNELS,
    MISSING_BLOCK_SIZE,
    UNKNOWN_ENDIANNESS,
    UNSUPPORTED_TYPE,
    MALFORMED_ENTRY,
    MALFORMED_BITS,
    MALFORMED_EXPRESSION,
    EXPRESSION_CYCLE,
}

/** A named parse refusal; [message] always says which channel or field failed. */
class IniDefinitionException(
    val reason: IniParseError,
    message: String,
) : Exception(message)

/** Everything the pure parser extracts from an ECU definition `.ini` file. */
data class ParsedIni(
    val signature: String,
    val family: EcuFamily?,
    val manifest: ChannelManifest,
    val channelCount: Int = manifest.catalogue.size,
    /** Channels whose expressions v2 cannot carry; omitted from the catalogue. */
    val skippedChannels: List<String> = emptyList(),
)

/**
 * The phone's pure `.ini` definition parser (Spec #98, Ticket A item 2).
 *
 * It matches the reference parser `docs/spec/fixtures/build-fixture.mjs` on
 * `[OutputChannels]` scalar/bits entries, offsets by type, scale/translate/
 * units, bit spans, expressions, signature, endianness, `ochBlockSize` and
 * the msEnvelope_1.0 status byte. It performs no file IO and no network access:
 * callers hand it text.
 *
 * A definition is a full dump, not a dashboard's closure, so the resulting
 * [ChannelManifest] carries every expressible channel in both `entries` and
 * `catalogue`. Channels whose expressions need v2-deferred helpers (`timeNow`,
 * `table()`, strings, stateful helpers) or read such a channel are omitted and
 * reported in [ParsedIni.skippedChannels], exactly as the bundle catalogue
 * rules require.
 */
object IniDefinitionParser {

    private val TYPE_MAP = mapOf(
        "U08" to "u8",
        "S08" to "i8",
        "U16" to "u16",
        "S16" to "i16",
        "U32" to "u32",
        "S32" to "i32",
        "F32" to "f32",
    )

    private val SIGNATURE = Regex("""(?m)^\s*signature\s*=\s*"([^"]+)"""")
    private val ENDIANNESS = Regex("""(?m)^\s*endianness\s*=\s*(\w+)""")
    private val BLOCK_SIZE = Regex("""(?m)^\s*ochBlockSize\s*=\s*(\d+)""")
    private val RAW_LINE = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(scalar|bits)\s*,\s*(.*)$""")
    private val EXPR_LINE = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*\{(.*)\}\s*(?:,\s*(.*))?$""")
    private val BITS_SPAN = Regex("""\[(\d+):(\d+)]""")
    private val ASSIGNMENT_NAME = Regex("""^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=""")

    /**
     * Decodes `.ini` bytes as UTF-8 when valid, falling back to ISO-8859-1 for
     * legacy Windows/TunerStudio files (degree signs are byte 0xB0 there) and
     * stripping a UTF-8 BOM. Never produces replacement characters for a real
     * unit string.
     */
    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val decoded = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
        return decoded.removePrefix("\uFEFF")
    }

    /**
     * Reads the declared `[MegaTune]` signature without parsing channels.
     * Runs the same preprocessor and signature extraction as [parse], returning
     * null when the signature is absent, blank, or the text cannot be
     * preprocessed.
     */
    fun peekSignature(text: String): String? {
        val source = runCatching { preprocess(text, emptySet()) }.getOrNull() ?: return null
        return extractSignature(source)
    }

    private fun extractSignature(source: String): String? =
        SIGNATURE.find(source)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun parse(text: String, symbols: Set<String> = emptySet()): ParsedIni {
        val source = preprocess(text, symbols)
        val signature = extractSignature(source)
            ?: throw IniDefinitionException(
                IniParseError.MISSING_SIGNATURE,
                "The definition has no [MegaTune] signature line.",
            )

        val section = extractSection(source, "OutputChannels")
            ?: throw IniDefinitionException(
                IniParseError.MISSING_OUTPUT_CHANNELS,
                "The definition has no [OutputChannels] section.",
            )

        val byteOrder = ENDIANNESS.find(source)?.groupValues?.get(1)?.lowercase()?.let { raw ->
            when (raw) {
                "little" -> ByteOrder.little
                "big" -> ByteOrder.big
                else -> throw IniDefinitionException(
                    IniParseError.UNKNOWN_ENDIANNESS,
                    "Unsupported endianness \"$raw\"; expected big or little.",
                )
            }
        } ?: ByteOrder.little

        val blockSize = BLOCK_SIZE.find(source)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?: throw IniDefinitionException(
                IniParseError.MISSING_BLOCK_SIZE,
                "The definition has no positive [OutputChannels] ochBlockSize.",
            )

        val rawChannels = LinkedHashMap<String, ChannelEntry>()
        val expressions = LinkedHashMap<String, ExpressionSpec>()

        for (rawLine in section.lines()) {
            val line = rawLine.substringBefore(';').trim()
            if (line.isEmpty()) continue

            val rawMatch = RAW_LINE.matchEntire(line)
            if (rawMatch != null) {
                val name = rawMatch.groupValues[1]
                val kind = rawMatch.groupValues[2]
                val rest = rawMatch.groupValues[3]
                rawChannels[name] = parseChannelLine(name, kind, rest)
                continue
            }

            val exprMatch = EXPR_LINE.matchEntire(line)
            if (exprMatch != null) {
                val name = exprMatch.groupValues[1]
                val expressionText = exprMatch.groupValues[2]
                val units = exprMatch.groupValues[3]
                    .substringBefore(',')
                    .let(::stripQuotes)
                    .takeIf { it.isNotEmpty() }
                val parsed = try {
                    IniExpressionParser.parse(expressionText)
                } catch (e: ExpressionSyntaxException) {
                    throw IniDefinitionException(
                        IniParseError.MALFORMED_EXPRESSION,
                        "Channel \"$name\": ${e.message}",
                    )
                }
                val variables = LinkedHashSet<String>()
                collectVariables(parsed, variables)
                expressions[name] = ExpressionSpec(name, parsed, units, variables)
            } else if (Regex("""^[A-Za-z_][A-Za-z0-9_]*\s*=\s*\{""").containsMatchIn(line)) {
                val name = line.substringBefore('=').trim()
                throw IniDefinitionException(
                    IniParseError.MALFORMED_EXPRESSION,
                    "Channel \"$name\": expression is missing its closing brace.",
                )
            }
        }

        val rawLower = rawChannels.keys.associateBy { it.lowercase() }
        val exprLower = expressions.values.associateBy { it.name.lowercase() }

        // Tune constants live outside [OutputChannels]. Real MS3 INIs mix their
        // case with output channels (`Stoich = { stoich }`), so an identifier
        // that names a constant is a value read, not a channel dependency.
        val constants = HashSet<String>()
        for (sectionName in listOf("Constants", "PcVariables")) {
            val body = extractSection(source, sectionName) ?: continue
            for (line in body.lines()) {
                ASSIGNMENT_NAME.find(line)?.groupValues?.get(1)?.let(constants::add)
            }
        }
        val constantsLower = constants.mapTo(HashSet()) { it.lowercase() }

        fun dependencyOf(variable: String): ExpressionSpec? {
            val key = variable.lowercase()
            if (key in rawLower) return null
            if (variable in constants) return null
            expressions[variable]?.let { return it }
            if (key in constantsLower) return null
            return exprLower[key]
        }

        // Mark channels the v2 catalogue cannot carry, propagating the skip to
        // expressions that read a skipped expression.
        val skippedReasons = LinkedHashMap<String, String>()
        for (expr in expressions.values) {
            unexpressible(expr.body)?.let { reason ->
                skippedReasons[expr.name.lowercase()] = reason
            }
        }
        var changed = true
        while (changed) {
            changed = false
            for (expr in expressions.values) {
                val key = expr.name.lowercase()
                if (key in skippedReasons) continue
                for (variable in expr.variables) {
                    val dependency = dependencyOf(variable) ?: continue
                    if (dependency.name.lowercase() in skippedReasons) {
                        skippedReasons[key] = "depends on skipped $variable"
                        changed = true
                        break
                    }
                }
            }
        }

        // Dependency order among expressions, with cycles refused by name.
        val state = HashMap<String, Int>()
        val stack = ArrayList<String>()
        val ordered = ArrayList<ExpressionSpec>(expressions.size)
        fun visit(expr: ExpressionSpec) {
            val key = expr.name.lowercase()
            when (state[key]) {
                2 -> return
                1 -> {
                    val start = stack.indexOf(key).coerceAtLeast(0)
                    val cycle = (stack.subList(start, stack.size) + key)
                        .joinToString(" -> ") { k ->
                            expressions.values.firstOrNull { it.name.equals(k, ignoreCase = true) }?.name ?: k
                        }
                    throw IniDefinitionException(
                        IniParseError.EXPRESSION_CYCLE,
                        "Expression cycle: $cycle",
                    )
                }
            }
            state[key] = 1
            stack.add(key)
            for (variable in expr.variables) {
                dependencyOf(variable)?.let(::visit)
            }
            stack.removeAt(stack.lastIndex)
            state[key] = 2
            ordered.add(expr)
        }
        for (expr in expressions.values) visit(expr)

        // Channel names match case-insensitively (bundle contract), and real MS3
        // INIs contain e.g. raw `TPSdot` plus a `tpsDOT = { TPSdot }` alias or
        // `egoV2`/`egov2`. Keep one entry per lower-case name, raw first.
        val rawList = rawChannels.values.distinctBy { it.name.lowercase() }
        val seenNames = rawList.mapTo(HashSet()) { it.name.lowercase() }
        val expressionEntries = ordered
            .filter { it.name.lowercase() !in skippedReasons }
            .filter { seenNames.add(it.name.lowercase()) }
            .map { spec ->
                ChannelEntry(
                    name = spec.name,
                    source = EntrySource.expression,
                    expression = toExpr(spec.body),
                    units = spec.units,
                )
            }
        val catalogue = rawList + expressionEntries
        val skipped = expressions.values
            .filter { it.name.lowercase() in skippedReasons }
            .map { it.name }

        val manifest = ChannelManifest(
            envelope = "msEnvelope_1.0",
            byteOrder = byteOrder,
            blockSize = blockSize,
            hasStatusByte = true,
            crc = "crc32-ieee",
            entries = catalogue,
            catalogue = catalogue,
        )
        return ParsedIni(
            signature = signature,
            family = DefinitionMatching.detectFamily(signature),
            manifest = manifest,
            channelCount = catalogue.size,
            skippedChannels = skipped,
        )
    }

    private fun parseChannelLine(name: String, kind: String, rest: String): ChannelEntry {
        val parts = rest.split(',').map { it.trim() }
        val typeName = parts.getOrNull(0).orEmpty()
        val type = TYPE_MAP[typeName]
            ?: throw IniDefinitionException(
                IniParseError.UNSUPPORTED_TYPE,
                "Channel \"$name\": unsupported type \"$typeName\".",
            )
        if (parts.size < 2) {
            throw IniDefinitionException(
                IniParseError.MALFORMED_ENTRY,
                "Channel \"$name\": missing offset.",
            )
        }
        val offset = parts[1].toIntOrNull()
        if (offset == null || offset < 0) {
            throw IniDefinitionException(
                IniParseError.MALFORMED_ENTRY,
                "Channel \"$name\": invalid offset \"${parts[1]}\".",
            )
        }
        if (kind == "bits") {
            val spanSource = parts.drop(2).joinToString(",")
            val span = BITS_SPAN.find(spanSource)
                ?: throw IniDefinitionException(
                    IniParseError.MALFORMED_BITS,
                    "Channel \"$name\": bits entry has no [msb:lsb] span.",
                )
            // INI `[start:end]` is inclusive at both ends (TunerStudio / Speeduino
            // `[0:7]` is a byte, `[5:7]` is three bits): position is the start bit,
            // count is the width. (build-fixture.mjs has a documented msb:lsb
            // misreading for the single `[0:2]` entry in the demo fixture.)
            val start = span.groupValues[1].toIntOrNull()
            val end = span.groupValues[2].toIntOrNull()
            if (start == null || end == null || end < start) {
                throw IniDefinitionException(
                    IniParseError.MALFORMED_BITS,
                    "Channel \"$name\": invalid bit span \"${span.value}\".",
                )
            }
            return ChannelEntry(
                name = name,
                source = EntrySource.raw,
                raw = RawSpec(offset, type),
                bits = BitsSpec(position = start, count = end - start + 1),
                scale = 1.0,
                translate = 0.0,
                units = null,
            )
        }
        val units = parts.getOrNull(2)?.let(::stripQuotes)?.takeIf { it.isNotEmpty() }
        val scale = if (parts.size > 3) numberOrDefault(parts[3], 1.0) else 1.0
        val translate = if (parts.size > 4) numberOrDefault(parts[4], 0.0) else 0.0
        return ChannelEntry(
            name = name,
            source = EntrySource.raw,
            raw = RawSpec(offset, type),
            bits = null,
            scale = scale,
            translate = translate,
            units = units,
        )
    }

    /** JavaScript `Number(part)` semantics used by the reference parser. */
    private fun numberOrDefault(part: String, fallback: Double): Double {
        val clean = part.trim()
        if (clean.isEmpty()) return 0.0
        return clean.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
    }

    private fun stripQuotes(value: String): String {
        var clean = value.trim()
        if (clean.startsWith("\"")) clean = clean.substring(1)
        if (clean.endsWith("\"")) clean = clean.dropLast(1)
        return clean.trim()
    }

    private data class ConditionalFrame(
        val parentActive: Boolean,
        var taken: Boolean,
        var active: Boolean,
    )

    /**
     * Applies the INI preprocessor's `#if`/`#elif`/`#else`/`#endif`,
     * `#set` and `#unset` lines before any section is read. Real MS3Pro/Speeduino
     * files guard whole channels with `#if CELSIUS` (metric vs imperial) and
     * `#if LAMBDA` / `#if NARROW_BAND_EGO`; parsing both arms and keeping the
     * last one gave duplicate channels and the wrong branch. [symbols] seeds
     * symbols the way TunerStudio's project settings do for `CELSIUS`.
     */
    private fun preprocess(text: String, symbols: Set<String>): String {
        val activeSymbols = HashSet(symbols)
        val stack = ArrayList<ConditionalFrame>()
        var active = true
        val out = ArrayList<String>()
        for (rawLine in text.lines()) {
            val trimmed = rawLine.trimStart()
            if (trimmed.startsWith("#")) {
                val directive = trimmed.substring(1).substringBefore(';').trim()
                val keyword = directive.substringBefore(' ').trim().lowercase()
                val argument = directive.substringAfter(' ', "").trim()
                when (keyword) {
                    "if" -> {
                        val condition = evaluateCondition(argument, activeSymbols)
                        val frame = ConditionalFrame(active, condition, active && condition)
                        stack.add(frame)
                        active = frame.active
                    }
                    "elif" -> {
                        val frame = stack.lastOrNull()
                        if (frame != null) {
                            val condition = !frame.taken && evaluateCondition(argument, activeSymbols)
                            if (condition) frame.taken = true
                            frame.active = frame.parentActive && condition
                            active = frame.active
                        }
                    }
                    "else" -> {
                        val frame = stack.lastOrNull()
                        if (frame != null) {
                            frame.active = frame.parentActive && !frame.taken
                            frame.taken = true
                            active = frame.active
                        }
                    }
                    "endif" -> {
                        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                        active = stack.lastOrNull()?.active ?: true
                    }
                    "set" -> if (active) {
                        argument.substringBefore(' ').trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let(activeSymbols::add)
                    }
                    "unset" -> if (active) {
                        argument.substringBefore(' ').trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let(activeSymbols::remove)
                    }
                }
                continue
            }
            if (active) out.add(rawLine)
        }
        return out.joinToString("\n")
    }

    private fun evaluateCondition(expression: String, symbols: Set<String>): Boolean {
        var clean = expression.trim()
        if (clean.isEmpty()) return false
        var negate = false
        while (clean.startsWith("!")) {
            negate = !negate
            clean = clean.drop(1).trim()
        }
        val value = clean in symbols
        return if (negate) !value else value
    }

    private fun extractSection(text: String, name: String): String? {
        val lines = text.lines()
        val header = "[$name]"
        var start = -1
        for ((index, line) in lines.withIndex()) {
            if (line.trim() == header) {
                start = index + 1
                break
            }
        }
        if (start < 0) return null
        val body = ArrayList<String>()
        for (index in start until lines.size) {
            val line = lines[index]
            if (line.trimStart().startsWith("[")) break
            body.add(line)
        }
        return body.joinToString("\n")
    }

    // -- expressions ---------------------------------------------------------

    private val DEFERRED_HELPERS = setOf(
        "table",
        "stringvalue",
        "bitstringvalue",
        "timenow",
        "lastvalue",
        "maxvalue",
        "minvalue",
        "accumulate",
        "smoothbasic",
        "pastvalue",
    )

    private val AST_V1_FUNCTIONS = setOf(
        "abs", "round", "floor", "ceil", "sqrt", "log", "exp",
        "sin", "cos", "tan", "asin", "acos", "atan", "pow", "atan2", "min", "max",
    )

    private fun unexpressible(expr: PExpr): String? = when (expr) {
        is PExpr.Num, is PExpr.Bool -> null
        is PExpr.Str -> "string literal"
        is PExpr.Var -> if (expr.name.lowercase() in DEFERRED_HELPERS) expr.name else null
        is PExpr.Un -> unexpressible(expr.a)
        is PExpr.Bin -> unexpressible(expr.a) ?: unexpressible(expr.b)
        is PExpr.Tern -> unexpressible(expr.c)
            ?: unexpressible(expr.t)
            ?: unexpressible(expr.f)
        is PExpr.Call -> {
            if (expr.fn.lowercase() !in AST_V1_FUNCTIONS) {
                "${expr.fn}()"
            } else {
                expr.args.firstNotNullOfOrNull(::unexpressible)
            }
        }
    }

    private fun collectVariables(expr: PExpr, out: MutableSet<String>) {
        when (expr) {
            is PExpr.Num, is PExpr.Bool, is PExpr.Str -> Unit
            is PExpr.Var -> out.add(expr.name)
            is PExpr.Un -> collectVariables(expr.a, out)
            is PExpr.Bin -> {
                collectVariables(expr.a, out)
                collectVariables(expr.b, out)
            }
            is PExpr.Tern -> {
                collectVariables(expr.c, out)
                collectVariables(expr.t, out)
                collectVariables(expr.f, out)
            }
            is PExpr.Call -> expr.args.forEach { collectVariables(it, out) }
        }
    }

    private fun toExpr(expr: PExpr): Expr = when (expr) {
        is PExpr.Num -> Expr.Num(expr.value)
        is PExpr.Bool -> Expr.Num(if (expr.value) 1.0 else 0.0)
        is PExpr.Str -> error("string literals are unexpressible and filtered before conversion")
        is PExpr.Var -> Expr.Var(expr.name)
        is PExpr.Un -> Expr.Un(expr.op, toExpr(expr.a))
        is PExpr.Bin -> Expr.Bin(expr.op, toExpr(expr.a), toExpr(expr.b))
        is PExpr.Tern -> Expr.Tern(toExpr(expr.c), toExpr(expr.t), toExpr(expr.f))
        is PExpr.Call -> Expr.Call(expr.fn, expr.args.map(::toExpr))
    }

    private data class ExpressionSpec(
        val name: String,
        val body: PExpr,
        val units: String?,
        val variables: Set<String>,
    )
}

private sealed interface PExpr {
    data class Num(val value: Double) : PExpr
    data class Bool(val value: Boolean) : PExpr
    data class Str(val value: String) : PExpr
    data class Var(val name: String) : PExpr
    data class Un(val op: String, val a: PExpr) : PExpr
    data class Bin(val op: String, val a: PExpr, val b: PExpr) : PExpr
    data class Tern(val c: PExpr, val t: PExpr, val f: PExpr) : PExpr
    data class Call(val fn: String, val args: List<PExpr>) : PExpr
}

class ExpressionSyntaxException(message: String) : Exception(message)

/**
 * Parses INI expression text into the small AST [PExpr]. Mirrors LibreTune's
 * expression grammar (operators, precedence, ternary, calls, hex literals,
 * strings) so the parser can tell expressible catalogue entries from the ones
 * AST v1 defers.
 */
private object IniExpressionParser {

    private sealed interface Token {
        data class Number(val value: Double) : Token
        data class Name(val text: String) : Token
        data class Text(val value: String) : Token
        data class Punct(val text: String) : Token
    }

    fun parse(input: String): PExpr = Parser(lex(input)).parseAll()

    private fun lex(input: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch.isWhitespace() || ch == '{' || ch == '}' -> i++
                ch == '(' || ch == ')' || ch == ',' || ch == '?' || ch == ':' -> {
                    tokens.add(Token.Punct(ch.toString()))
                    i++
                }
                ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == '%' ||
                    ch == '~' || ch == '^' -> {
                    tokens.add(Token.Punct(ch.toString()))
                    i++
                }
                ch == '!' -> {
                    if (i + 1 < input.length && input[i + 1] == '=') {
                        tokens.add(Token.Punct("!="))
                        i += 2
                    } else {
                        tokens.add(Token.Punct("!"))
                        i++
                    }
                }
                ch == '=' -> {
                    if (i + 1 < input.length && input[i + 1] == '=') {
                        tokens.add(Token.Punct("=="))
                        i += 2
                    } else {
                        throw ExpressionSyntaxException(
                            "Unexpected '=' (assignment is not an expression)",
                        )
                    }
                }
                ch == '<' -> {
                    val next = input.getOrNull(i + 1)
                    when (next) {
                        '=' -> { tokens.add(Token.Punct("<=")); i += 2 }
                        '<' -> { tokens.add(Token.Punct("<<")); i += 2 }
                        else -> { tokens.add(Token.Punct("<")); i++ }
                    }
                }
                ch == '>' -> {
                    val next = input.getOrNull(i + 1)
                    when (next) {
                        '=' -> { tokens.add(Token.Punct(">=")); i += 2 }
                        '>' -> { tokens.add(Token.Punct(">>")); i += 2 }
                        else -> { tokens.add(Token.Punct(">")); i++ }
                    }
                }
                ch == '&' -> {
                    if (input.getOrNull(i + 1) == '&') {
                        tokens.add(Token.Punct("&&"))
                        i += 2
                    } else {
                        tokens.add(Token.Punct("&"))
                        i++
                    }
                }
                ch == '|' -> {
                    if (input.getOrNull(i + 1) == '|') {
                        tokens.add(Token.Punct("||"))
                        i += 2
                    } else {
                        tokens.add(Token.Punct("|"))
                        i++
                    }
                }
                ch == '"' -> {
                    val sb = StringBuilder()
                    i++
                    var closed = false
                    while (i < input.length) {
                        if (input[i] == '"') {
                            closed = true
                            i++
                            break
                        }
                        sb.append(input[i])
                        i++
                    }
                    if (!closed) throw ExpressionSyntaxException("Unterminated string literal")
                    tokens.add(Token.Text(sb.toString()))
                }
                ch == '0' && (input.getOrNull(i + 1) == 'x' || input.getOrNull(i + 1) == 'X') -> {
                    i += 2
                    val start = i
                    while (i < input.length && input[i].isDigit() || i < input.length &&
                        input[i].lowercaseChar() in 'a'..'f'
                    ) i++
                    val hex = input.substring(start, i)
                    if (hex.isEmpty()) throw ExpressionSyntaxException("Malformed hex literal")
                    val value = hex.toLongOrNull(16)
                        ?: throw ExpressionSyntaxException("Malformed hex literal '0x$hex'")
                    tokens.add(Token.Number(value.toDouble()))
                }
                ch.isDigit() || (ch == '.' && input.getOrNull(i + 1)?.isDigit() == true) -> {
                    val start = i
                    while (i < input.length && (input[i].isDigit() || input[i] == '.')) i++
                    if (i < input.length && (input[i] == 'e' || input[i] == 'E')) {
                        var j = i + 1
                        if (j < input.length && (input[j] == '+' || input[j] == '-')) j++
                        if (j < input.length && input[j].isDigit()) {
                            while (j < input.length && input[j].isDigit()) j++
                            i = j
                        }
                    }
                    val text = input.substring(start, i)
                    val value = text.toDoubleOrNull()
                        ?: throw ExpressionSyntaxException("Malformed number literal '$text'")
                    tokens.add(Token.Number(value))
                }
                ch.isLetter() || ch == '_' || ch == '$' -> {
                    val start = i
                    i++
                    // Dotted names occur in real INIs (`array.boardFuelOutputs`);
                    // they stay one variable/call argument so the evaluator can
                    // treat the unexpressible helper as catalogue-skipped.
                    while (i < input.length &&
                        (input[i].isLetterOrDigit() || input[i] == '_' || input[i] == '.')
                    ) i++
                    tokens.add(Token.Name(input.substring(start, i)))
                }
                else -> throw ExpressionSyntaxException("Unexpected character '$ch' in expression")
            }
        }
        return tokens
    }

    private class Parser(private val tokens: List<Token>) {
        private var pos = 0
        private var depth = 0

        fun parseAll(): PExpr {
            val expr = parseExpr()
            if (pos != tokens.size) {
                throw ExpressionSyntaxException("Unexpected trailing input after expression")
            }
            return expr
        }

        private fun parseExpr(): PExpr {
            depth++
            if (depth > 64) throw ExpressionSyntaxException("Expression nested deeper than 64 levels")
            try {
                return parseConditional()
            } finally {
                depth--
            }
        }

        private fun parseConditional(): PExpr {
            val node = parseLogicalOr()
            if (match("?")) {
                val whenTrue = parseExpr()
                if (!match(":")) throw ExpressionSyntaxException("Expected ':' in ternary expression")
                val whenFalse = parseExpr()
                return PExpr.Tern(node, whenTrue, whenFalse)
            }
            return node
        }

        private fun parseLogicalOr(): PExpr {
            var node = parseLogicalAnd()
            while (match("||")) node = PExpr.Bin("||", node, parseLogicalAnd())
            return node
        }

        private fun parseLogicalAnd(): PExpr {
            var node = parseBitwiseOr()
            while (match("&&")) node = PExpr.Bin("&&", node, parseBitwiseOr())
            return node
        }

        private fun parseBitwiseOr(): PExpr {
            var node = parseBitwiseXor()
            while (match("|")) node = PExpr.Bin("|", node, parseBitwiseXor())
            return node
        }

        private fun parseBitwiseXor(): PExpr {
            var node = parseBitwiseAnd()
            while (match("^")) node = PExpr.Bin("^", node, parseBitwiseAnd())
            return node
        }

        private fun parseBitwiseAnd(): PExpr {
            var node = parseEquality()
            while (match("&")) node = PExpr.Bin("&", node, parseEquality())
            return node
        }

        private fun parseEquality(): PExpr {
            var node = parseComparison()
            while (true) {
                when {
                    match("==") -> node = PExpr.Bin("==", node, parseComparison())
                    match("!=") -> node = PExpr.Bin("!=", node, parseComparison())
                    else -> return node
                }
            }
        }

        private fun parseComparison(): PExpr {
            var node = parseShift()
            while (true) {
                val op = when {
                    match("<=") -> "<="
                    match(">=") -> ">="
                    match("<") -> "<"
                    match(">") -> ">"
                    else -> return node
                }
                node = PExpr.Bin(op, node, parseShift())
            }
        }

        private fun parseShift(): PExpr {
            var node = parseAdditive()
            while (true) {
                val op = when {
                    match("<<") -> "<<"
                    match(">>") -> ">>"
                    else -> return node
                }
                node = PExpr.Bin(op, node, parseAdditive())
            }
        }

        private fun parseAdditive(): PExpr {
            var node = parseMultiplicative()
            while (true) {
                val op = when {
                    match("+") -> "+"
                    match("-") -> "-"
                    else -> return node
                }
                node = PExpr.Bin(op, node, parseMultiplicative())
            }
        }

        private fun parseMultiplicative(): PExpr {
            var node = parseUnary()
            while (true) {
                val op = when {
                    match("*") -> "*"
                    match("/") -> "/"
                    match("%") -> "%"
                    else -> return node
                }
                node = PExpr.Bin(op, node, parseUnary())
            }
        }

        private fun parseUnary(): PExpr {
            return when {
                match("-") -> PExpr.Un("-", parseUnary())
                match("!") -> PExpr.Un("!", parseUnary())
                match("~") -> PExpr.Un("~", parseUnary())
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): PExpr {
            val token = advance()
                ?: throw ExpressionSyntaxException("Unexpected end of expression")
            return when (token) {
                is Token.Number -> PExpr.Num(token.value)
                is Token.Text -> PExpr.Str(token.value)
                is Token.Name -> when {
                    token.text == "true" -> PExpr.Bool(true)
                    token.text == "false" -> PExpr.Bool(false)
                    match("(") -> {
                        val args = ArrayList<PExpr>()
                        if (!match(")")) {
                            while (true) {
                                args.add(parseExpr())
                                if (match(")")) break
                                if (!match(",")) {
                                    throw ExpressionSyntaxException("Expected ',' or ')'")
                                }
                            }
                        }
                        PExpr.Call(token.text, args)
                    }
                    else -> PExpr.Var(token.text)
                }
                is Token.Punct -> {
                    if (token.text == "(") {
                        val inner = parseExpr()
                        if (!match(")")) throw ExpressionSyntaxException("Expected ')'")
                        inner
                    } else {
                        throw ExpressionSyntaxException("Unexpected token '${token.text}'")
                    }
                }
            }
        }

        private fun advance(): Token? = if (pos < tokens.size) tokens[pos++] else null

        private fun match(text: String): Boolean {
            val token = tokens.getOrNull(pos)
            if (token is Token.Punct && token.text == text) {
                pos++
                return true
            }
            return false
        }
    }
}
