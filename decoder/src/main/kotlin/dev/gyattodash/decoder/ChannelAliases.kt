package dev.gyattodash.decoder

/**
 * Canonical channel names and the ECU-specific names they may be published
 * under, mirroring LibreTune's desktop alias table (the same alias machinery
 * the `.gdash` exporter resolves gauges through before writing `entries` and
 * `catalogue`).
 *
 * Conversion uses this to map a dashboard authored with canonical names
 * (`oilPressure`, `afr`, `battery`, `speed`, `clt`, ...) onto the channel names
 * a concrete ECU definition publishes (`oil_pressure`, `afr1`,
 * `batteryVoltage`, `vss1`, `coolant`, ...). Lookup is bidirectional: a
 * candidate name in an older definition can also map to the target's canonical
 * channel (for example `manifoldPressure` -> `map`).
 */
object ChannelAliases {

    private val GROUPS: List<Pair<String, List<String>>> = listOf(
        "rpm" to listOf(
            "RPMValue", "rpm", "RPM", "engineSpeed", "rpmSensor", "engineRPM",
        ),
        "afr" to listOf(
            "AFRValue", "RealAFRValue", "afr", "AFR", "afr1",
        ),
        "coolant" to listOf(
            "coolant", "CLTValue", "clt", "CLT", "coolantTemp",
        ),
        "map" to listOf(
            "MAPValue", "map", "MAP", "manifoldPressure", "fuelLoad",
        ),
        "tps" to listOf(
            "TPSValue", "tps", "TPS", "throttlePosition", "throttle",
        ),
        "battery" to listOf(
            "VBatt", "vBatt", "battery", "Battery", "vbatt", "batteryVoltage",
            "batteryVolt", "batt", "vbat",
        ),
        "iat" to listOf(
            "IATValue", "iat", "IAT", "intakeAirTemp", "intake", "mat", "MAT",
        ),
        "advance" to listOf(
            "correctedIgnitionAdvance", "baseIgnitionAdvance", "runningAdvance",
            "SA", "advance", "timing", "ignitionAdvance", "ignAdv", "Advance",
        ),
        "ve" to listOf(
            "veValue", "VE1", "ve1", "veMain", "VEValue", "ve", "VE", "veCurr",
        ),
        "boost" to listOf(
            "boostControlTarget", "boostOutput", "boostPressure", "boost", "Boost",
        ),
        "speed" to listOf(
            "vehicleSpeedKph", "speed", "Speed", "wheelSpeed", "vss1",
            "VEHICLESPEED", "vehicleSpeed", "vss",
        ),
        "oilPressure" to listOf(
            "oilPressure", "OilPressure", "oilpress", "oil_pressure",
        ),
        "fuelLevel" to listOf(
            "fuelLevel", "FuelLevel", "fuel", "fuelTankLevel",
        ),
        "pulseWidth" to listOf(
            "actualLastInjection", "pulseWidth1", "pulseWidth", "pw1", "PW1",
        ),
        "dutyCycle" to listOf(
            "injectorDutyCycle", "dutyCycle", "injDuty", "InjectorDuty",
        ),
        "lambda" to listOf(
            "lambda", "Lambda", "lambdaValue", "wbo2", "lambda1",
        ),
        "dwell" to listOf(
            "sparkDwell", "sparkDwellValue", "dwell", "Dwell", "dwellAngle",
            "baseDwell",
        ),
        "baro" to listOf(
            "baroPressure", "baro", "BaroPressure",
        ),
        "afrTarget" to listOf(
            "targetAFR", "targetAfr", "afrTarget", "AFRTarget", "afrtgt1", "afrtgt2",
        ),
        "egt" to listOf(
            "egt1", "egt2", "egt3", "egt4", "egt5", "egt6", "egt7", "egt8", "egt",
        ),
        "correction" to listOf(
            "stftCorrection1", "stftCorrection2", "ltftCorrection1", "correction",
            "fuelCorrection", "egoCorrection",
        ),
        "sync" to listOf(
            "isMapValid", "sync", "engineSync", "hasSync", "triggerSync",
        ),
    )

    private data class Group(val canonical: String, val candidates: List<String>)

    private val byLower: Map<String, Group> = buildMap {
        for ((canonical, candidates) in GROUPS) {
            val names = (listOf(canonical) + candidates).distinctBy { it.lowercase() }
            val group = Group(canonical, names)
            for (name in names) putIfAbsent(name.lowercase(), group)
        }
    }

    /** The canonical group a name belongs to (canonical or candidate), if any. */
    fun canonicalFor(name: String): String? = byLower[name.trim().lowercase()]?.canonical

    /**
     * The target channel [sourceName] should map to through the alias table,
     * or null when the name is unknown or none of its group's names exist in
     * [targetNames]. Exact and case-insensitive matches are decided by the
     * caller first; this is the alias step.
     */
    fun targetFor(sourceName: String, targetNames: List<String>): String? {
        val source = sourceName.trim()
        if (source.isEmpty()) return null
        val sourceLower = source.lowercase()
        val group = byLower[sourceLower] ?: return null
        if (group.canonical.lowercase() != sourceLower) {
            // A candidate name resolving back to a canonical channel the target
            // publishes (for example `manifoldPressure` -> `map`).
            targetNames.firstOrNull { it.equals(group.canonical, ignoreCase = true) }?.let {
                return it
            }
        }
        for (candidate in group.candidates) {
            targetNames.firstOrNull { it.equals(candidate, ignoreCase = true) }?.let {
                return it
            }
        }
        return null
    }
}
