package dev.gyattodash.decoder

/**
 * The MegaSquirt controller models the definition wizard offers, grouped by
 * their ECU family. [id] is the stable enum name for saved wizard state.
 */
enum class MegaSquirtModel(val family: EcuFamily, val label: String) {
    MS3(EcuFamily.MS3, "MS3 / MS3-Gold"),
    MS3_PRO(EcuFamily.MS3, "MS3-Pro (gen 1) / MS3-Pro-module ECUs"),
    MS3_PRO_EVO(EcuFamily.MS3, "MS3-Pro Evo"),
    MS3_PRO_ULTIMATE(EcuFamily.MS3, "MS3-Pro Ultimate"),
    MS2(EcuFamily.MS2, "MS2"),
    MICROSQUIRT(EcuFamily.MS2, "MicroSquirt"),
    MSPNP2(EcuFamily.MS2, "MSPNP2"),
    MICROSQUIRT_MODULE(EcuFamily.MS2, "MicroSquirt Module");

    val id: String get() = name

    companion object {
        fun fromId(id: String?): MegaSquirtModel? {
            val clean = id?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return entries.firstOrNull { it.name == clean }
        }
    }
}

/** One curated MegaSquirt firmware release and the models it supports. */
data class MegaSquirtRelease(
    val key: String,
    val family: EcuFamily,
    val version: String,
    val label: String,
    val pageUrl: String,
    val packageName: String? = null,
    val signatures: List<String> = emptyList(),
    val expectedIniByModel: Map<MegaSquirtModel, List<String>> = emptyMap(),
) {
    val models: List<MegaSquirtModel>
        get() = MegaSquirtModel.entries.filter { it in expectedIniByModel }

    fun supports(model: MegaSquirtModel): Boolean = model in expectedIniByModel

    fun expectedIniNames(model: MegaSquirtModel): List<String> =
        expectedIniByModel[model].orEmpty()
}

/** What a connected MegaSquirt signature unambiguously suggests to the wizard. */
data class MegaSquirtPrefill(
    val family: EcuFamily,
    val release: MegaSquirtRelease,
    val model: MegaSquirtModel? = null,
    val expectedIniNames: List<String> = emptyList(),
)

/**
 * The static, local MegaSquirt firmware-package table (issue #110; ADR 0009):
 * every stable MS3 and MS2/Extra release page, model support and expected
 * `.ini` filenames. No network: the app links to the official page and reads
 * the user's own downloaded package.
 */
object MegaSquirtPackages {

    private const val MSEXTRA_BASE = "https://www.msextra.com/download/"

    private val ms3BaseModels: Map<MegaSquirtModel, List<String>> = mapOf(
        MegaSquirtModel.MS3 to listOf("ms3.ini"),
        MegaSquirtModel.MS3_PRO to listOf("ms3pro.ini"),
    )

    private val ms3ExtendedModels: Map<MegaSquirtModel, List<String>> = ms3BaseModels + mapOf(
        MegaSquirtModel.MS3_PRO_EVO to listOf("ms3pro-evo.ini"),
        MegaSquirtModel.MS3_PRO_ULTIMATE to listOf("ms3pro-ult.ini"),
    )

    private val ms2Models: Map<MegaSquirtModel, List<String>> = mapOf(
        MegaSquirtModel.MS2 to listOf("megasquirt2.ini"),
        MegaSquirtModel.MICROSQUIRT to listOf("microsquirt.ini"),
        MegaSquirtModel.MSPNP2 to listOf("mspnp2.ini", "ms2pnp.ini"),
        MegaSquirtModel.MICROSQUIRT_MODULE to listOf("microsquirt-module.ini"),
    )

    private val ms3Releases: List<MegaSquirtRelease> = listOf(
        ms3Release(
            version = "1.6.2",
            slug = "ms3-1-6-2-release-firmware",
            packageName = "ms3-release-1.6.2.zip",
            signatures = listOf("MS3 Format 0601.16P"),
            extended = true,
        ),
        ms3Release(
            version = "1.6.1",
            slug = "ms3-1-6-1-release-firmware",
            extended = true,
        ),
        ms3Release(
            version = "1.6.0",
            slug = "ms3-1-6-0-release-firmware",
            extended = true,
        ),
        ms3Release(
            version = "1.5.2",
            slug = "ms3-1-5-2-release-firmware",
            signatures = listOf("MS3 Format 0569.00P"),
            extended = true,
        ),
        ms3Release(
            version = "1.5.1",
            slug = "ms3-1-5-1-release-firmware",
            packageName = "ms3-release-1.5.1.zip",
            extended = true,
        ),
        ms3Release(version = "1.5.0", slug = "ms3-1-5-0-release-firmware"),
        ms3Release(version = "1.4.1", slug = "ms3-1-4-1-release-firmware"),
        ms3Release(version = "1.4.0", slug = "ms3-1-4-0-release-firmware"),
        ms3Release(version = "1.3.4", slug = "ms3-1-3-4-release-firmware"),
        ms3Release(version = "1.2.4", slug = "ms3-1-2-4-firmware"),
        ms3Release(version = "1.2.0a", slug = "ms3-1-2-0-firmware"),
        ms3Release(version = "1.1.2", slug = "ms3-1-1-2-firmware"),
        ms3Release(version = "1.0.2", slug = "ms3-release-1-0-2-firmware"),
    )

    private val ms2Releases: List<MegaSquirtRelease> = listOf(
        ms2Release("3.4.4", "ms2-extra-3-4-4-release-firmware"),
        ms2Release("3.4.3", "ms2-extra-3-4-3-release-firmware"),
        ms2Release("3.4.2", "ms2extra-3-4-2-release-firmware"),
        ms2Release("3.4.1", "ms2extra-3-4-1-release-firmware"),
        ms2Release("3.4.0", "ms2extra-3-4-0-release-firmware"),
        ms2Release("3.3.3", "ms2extra-release-3-3-3-firmware"),
        ms2Release("3.2.5", "ms2extra-3-2-5-firmware"),
        ms2Release("3.2.1", "ms2extra-3-2-1-release-firmware"),
        ms2Release("3.1.1", "ms2extra-3-1-1-release-firmware"),
    )

    private fun ms3Release(
        version: String,
        slug: String,
        packageName: String? = null,
        signatures: List<String> = emptyList(),
        extended: Boolean = false,
    ): MegaSquirtRelease = MegaSquirtRelease(
        key = "ms3-$version",
        family = EcuFamily.MS3,
        version = version,
        label = "MS3 $version",
        pageUrl = MSEXTRA_BASE + slug + "/",
        packageName = packageName,
        signatures = signatures,
        expectedIniByModel = if (extended) ms3ExtendedModels else ms3BaseModels,
    )

    private fun ms2Release(version: String, slug: String): MegaSquirtRelease =
        MegaSquirtRelease(
            key = "ms2-$version",
            family = EcuFamily.MS2,
            version = version,
            label = "MS2/Extra $version",
            pageUrl = MSEXTRA_BASE + slug + "/",
            expectedIniByModel = ms2Models,
        )

    val models: List<MegaSquirtModel> = MegaSquirtModel.entries

    /** Curated releases, newest-first within each family. */
    val releases: List<MegaSquirtRelease> = ms3Releases + ms2Releases

    fun modelsFor(family: EcuFamily): List<MegaSquirtModel> =
        MegaSquirtModel.entries.filter { it.family == family }

    fun release(key: String?): MegaSquirtRelease? =
        releases.firstOrNull { it.key == key }

    /** Releases whose metadata supports [model]; empty when [model] is null. */
    fun releasesFor(model: MegaSquirtModel?): List<MegaSquirtRelease> {
        if (model == null) return emptyList()
        return releases.filter { it.supports(model) }
    }

    fun expectedIniNames(releaseKey: String?, model: MegaSquirtModel?): List<String> {
        if (model == null) return emptyList()
        return release(releaseKey)?.expectedIniNames(model).orEmpty()
    }

    /**
     * Matches a connected ECU's reported signature against the curated release
     * metadata (trimmed, case-insensitive). Returns a prefill only when exactly
     * one release declares it.
     */
    fun prefillForConnectedSignature(
        signature: String?,
        table: List<MegaSquirtRelease> = releases,
    ): MegaSquirtPrefill? {
        val clean = signature?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val matched = table.filter { release ->
            release.signatures.any { DefinitionMatching.sameSignature(it, clean) }
        }
        val release = matched.singleOrNull() ?: return null
        val model = release.models.singleOrNull()
        return MegaSquirtPrefill(
            family = release.family,
            release = release,
            model = model,
            expectedIniNames = model?.let(release::expectedIniNames).orEmpty(),
        )
    }
}
