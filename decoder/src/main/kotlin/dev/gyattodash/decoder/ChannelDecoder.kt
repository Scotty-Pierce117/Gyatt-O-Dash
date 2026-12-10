package dev.gyattodash.decoder

/**
 * What a renderer reads from: a named channel, or `null` when the manifest has
 * no entry for it. `null` means "hide the element" — never draw a zero, which
 * is why this returns a boxed `Double?` rather than a sentinel.
 */
interface ChannelSource {
    fun value(name: String): Double?
}

/**
 * One decoded frame.
 *
 * Keys are lower-cased: the desktop looks channels up case-insensitively, so
 * `rpm`, `RPM` and `RpmValue` all resolve the same way here. Two manifest
 * entries that differ only in case are a malformed bundle, not a preference.
 */
class ChannelValues internal constructor(
    private val byLowerName: Map<String, Double>,
) : ChannelSource {

    override fun value(name: String): Double? = byLowerName[name.lowercase()]

    /** Entries that actually decoded; missing channels are absent, not zero. */
    val size: Int get() = byLowerName.size

    fun names(): Set<String> = byLowerName.keys

    override fun toString(): String = "ChannelValues(${byLowerName.size} channels)"
}

/**
 * Turns realtime bytes into named channel values, driven entirely by a
 * bundle's manifest.
 *
 * The decoder knows nothing about the wire: it is handed a block (or an
 * envelope payload) and walks `entries` in order, which the spec defines as the
 * evaluation order.
 */
class ChannelDecoder(private val manifest: ChannelManifest) {

    init {
        val seen = HashSet<String>()
        for (entry in manifest.entries) {
            if (!seen.add(entry.name.lowercase())) {
                throw BundleException("duplicate channel name '${entry.name}'")
            }
        }
    }

    /** `payload` is an `msEnvelope_1.0` payload, status byte included if the manifest says so. */
    fun decodePayload(payload: ByteArray): ChannelValues {
        val header = if (manifest.hasStatusByte) 1 else 0
        if (payload.size < header) {
            throw IllegalArgumentException("payload holds no status byte")
        }
        return decode(payload, header, manifest.entries)
    }

    /** `block` is exactly the channel bytes, with no status byte and no envelope. */
    fun decodeBlock(block: ByteArray): ChannelValues = decode(block, 0, manifest.entries)

    /**
     * Decode a chosen set of entries — the effective closure after a remap —
     * in the order given. The list must preserve evaluation order, which the
     * catalogue and the authored closure both do by contract.
     */
    fun decodeBlock(block: ByteArray, entries: List<ChannelEntry>): ChannelValues =
        decode(block, 0, entries)

    /**
     * Decode one catalogue entry on demand: evaluate the catalogue front to
     * back, exactly as `entries` is evaluated, then read the requested value.
     * An unknown name is `null` (the renderer hides the element), never zero.
     */
    fun decodeCatalogueEntry(name: String, block: ByteArray): Double? {
        val catalogue = manifest.catalogue.ifEmpty { manifest.entries }
        val index = catalogue.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (index < 0) return null
        return decode(block, 0, catalogue.subList(0, index + 1)).value(name)
    }

    private fun decode(bytes: ByteArray, base: Int, entries: List<ChannelEntry>): ChannelValues {
        val available = bytes.size - base
        if (available < manifest.blockSize) {
            throw IllegalArgumentException(
                "block is $available bytes, manifest expects ${manifest.blockSize}",
            )
        }

        val values = LinkedHashMap<String, Double>(entries.size)
        for (entry in entries) {
            val value = when (entry.source) {
                EntrySource.raw -> decodeRaw(bytes, base, entry)
                EntrySource.expression -> {
                    val expr = entry.expression
                        ?: throw BundleException("channel '${entry.name}' is an expression with no AST")
                    try {
                        Expressions.evaluate(expr, values)
                    } catch (e: ExpressionException) {
                        // The desktop drops a channel whose expression fails;
                        // it does not invent a value for it.
                        null
                    }
                }
            }
            if (value != null) values[entry.name.lowercase()] = value
        }
        return ChannelValues(values)
    }

    private fun decodeRaw(bytes: ByteArray, base: Int, entry: ChannelEntry): Double? {
        val raw = entry.raw ?: throw BundleException("channel '${entry.name}' is raw with no spec")
        val width = widthOf(raw.type)
        val at = base + raw.offset
        if (raw.offset < 0 || at + width > bytes.size) return null

        val word = readWord(bytes, at, width, manifest.byteOrder)
        val type = raw.type.lowercase()
        // The desktop widens a signed value to i64 *before* shifting, so a bits
        // field reads the sign-extended bits. Match that exactly.
        val signed = when (type) {
            "i8" -> word.toByte().toLong()
            "i16" -> word.toShort().toLong()
            "i32" -> word.toInt().toLong()
            else -> word
        }

        val bits = entry.bits
        if (bits != null) {
            // A bits channel reads its whole backing word first, then shifts and
            // masks — the order matters for a signed storage type (spec § bits).
            val shifted = if (bits.position in 0..63) {
                signed.toULong() shr bits.position
            } else {
                0uL
            }
            val mask = if (bits.count >= 64) ULong.MAX_VALUE else (1uL shl bits.count) - 1uL
            return (shifted and mask).toDouble() * entry.scale + entry.translate
        }

        val numeric = when (type) {
            "u8", "u16", "u32" -> word.toULong().toDouble()
            "i8", "i16", "i32" -> signed.toDouble()
            "f32" -> Float.fromBits(word.toInt()).toDouble()
            else -> throw BundleException("channel '${entry.name}': unknown type '${raw.type}'")
        }
        return numeric * entry.scale + entry.translate
    }

    private fun widthOf(type: String): Int = when (type.lowercase()) {
        "u8", "i8" -> 1
        "u16", "i16" -> 2
        "u32", "i32", "f32" -> 4
        else -> throw BundleException("unknown type '$type'")
    }

    /** Assembles `width` bytes at `at` into a big-endian number, honouring the order. */
    private fun readWord(bytes: ByteArray, at: Int, width: Int, order: ByteOrder): Long {
        var v = 0L
        for (i in 0 until width) {
            val b = bytes[at + if (order == ByteOrder.big) i else width - 1 - i].toLong() and 0xFF
            v = (v shl 8) or b
        }
        return v
    }
}
