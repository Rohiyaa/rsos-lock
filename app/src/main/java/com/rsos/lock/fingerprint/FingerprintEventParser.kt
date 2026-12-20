package com.rsos.lock.fingerprint

enum class RawTouchEvent {
    DOWN,
    UP
}

data class InputDeviceCandidate(
    val path: String,
    val name: String,
    val isLikelyFingerprint: Boolean,
    val hasKeyEvents: Boolean,
    val score: Int
)

/**
 * Pure parser for Linux input events emitted by `getevent -lt /dev/input/eventX`
 * and device listings emitted by `getevent -lp`.
 */
object FingerprintEventParser {

    private val INPUT_NODE_REGEX = Regex("^/dev/input/event[0-9]+$")

    // Matches `getevent -lt` lines:
    //   [   123.456789] EV_KEY       KEY_FINGERPRINT      DOWN
    //   [   123.456789] EV_KEY       014a                 UP
    //   [   123.456789] EV_KEY       KEY_POWER            00000001
    private val GETEVENT_LABEL_REGEX = Regex(
        """^\s*(?:\[\s*[\d.]+\]\s+)?(\S+)\s+(\S+)\s+(\S+)\s*$"""
    )

    // Matches `getevent -lp` device headers:
    //   add device 4: /dev/input/event4
    private val ADD_DEVICE_REGEX = Regex("""^\s*add device \d+:\s*(/dev/input/event\d+)\s*$""")
    private val DEVICE_NAME_REGEX = Regex("""^\s*name:\s*"([^"]*)"\s*$""")

    private val HIGH_CONFIDENCE_KEYWORDS = listOf(
        "fingerprint",
        "fpc",
        "goodix",
        "uinput-fpc",
        "uinput-goodix",
        "gf_input",
        "silead",
        "egistec",
        "egis",
        "et5",
        "et7",
        "chipone",
        "qbt",
        "synaptics_fp"
    )

    private val MEDIUM_CONFIDENCE_KEYWORDS = listOf(
        "fp_key",
        "fpkey",
        "fprint",
        "biometric",
        "nav",
        "sensor"
    )

    fun isValidInputNodePath(path: String): Boolean {
        return INPUT_NODE_REGEX.matches(path.trim())
    }

    /**
     * Parses a single output line from `getevent -lt /dev/input/eventX` (or `getevent -t`).
     * Returns [RawTouchEvent.DOWN] or [RawTouchEvent.UP] for relevant transitions, or null
     * for sync/metadata/repeat events.
     */
    fun parseEventLine(line: String): RawTouchEvent? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null

        val match = GETEVENT_LABEL_REGEX.matchEntire(trimmed) ?: return null
        val type = match.groupValues[1]
        val code = match.groupValues[2]
        val value = match.groupValues[3]

        return when {
            type.equals("EV_KEY", ignoreCase = true) || type == "0001" -> {
                when {
                    value.equals("DOWN", ignoreCase = true) -> RawTouchEvent.DOWN
                    value.equals("UP", ignoreCase = true) -> RawTouchEvent.UP
                    value.equals("REPEAT", ignoreCase = true) -> null
                    value.equals("00000001", ignoreCase = true) || value == "1" -> RawTouchEvent.DOWN
                    value.equals("00000000", ignoreCase = true) || value == "0" -> RawTouchEvent.UP
                    else -> null
                }
            }

            type.equals("EV_ABS", ignoreCase = true) || type == "0003" -> {
                if (code.equals("ABS_MT_TRACKING_ID", ignoreCase = true) || code == "0039") {
                    if (value.equals("ffffffff", ignoreCase = true) || value == "-1") {
                        RawTouchEvent.UP
                    } else {
                        RawTouchEvent.DOWN
                    }
                } else {
                    null
                }
            }

            else -> null
        }
    }

    /**
     * Parses `getevent -lp` output into candidate input devices sorted so likely
     * fingerprint sensor nodes appear first.
     */
    fun parseDeviceCandidates(geteventLpOutput: String): List<InputDeviceCandidate> {
        val candidates = mutableListOf<InputDeviceCandidate>()
        var currentPath: String? = null
        var currentName = ""
        var currentHasKeys = false

        fun flushCurrent() {
            val path = currentPath ?: return
            val lowerName = currentName.lowercase()
            var score = 0
            var likely = false

            if (HIGH_CONFIDENCE_KEYWORDS.any { lowerName.contains(it) }) {
                score += 100
                likely = true
            } else if (MEDIUM_CONFIDENCE_KEYWORDS.any { lowerName.contains(it) }) {
                score += 50
                likely = true
            }

            if (lowerName.contains("uinput")) {
                score += 15
            }
            if (currentHasKeys) {
                score += 20
            }

            // Slightly penalize clearly unrelated common nodes to push them down the list.
            if (lowerName.contains("touchscreen") ||
                lowerName.contains("ts") ||
                lowerName.contains("headset") ||
                lowerName.contains("volume") ||
                lowerName.contains("pmic") ||
                lowerName.contains("qpnp") ||
                lowerName.contains("gpio-keys") ||
                lowerName.contains("pwrkey")
            ) {
                if (!likely) score -= 10
            }

            candidates.add(
                InputDeviceCandidate(
                    path = path,
                    name = currentName.ifBlank { "Unnamed input device" },
                    isLikelyFingerprint = likely,
                    hasKeyEvents = currentHasKeys,
                    score = score
                )
            )
        }

        for (rawLine in geteventLpOutput.lineSequence()) {
            val addMatch = ADD_DEVICE_REGEX.matchEntire(rawLine)
            if (addMatch != null) {
                flushCurrent()
                currentPath = addMatch.groupValues[1]
                currentName = ""
                currentHasKeys = false
                continue
            }

            if (currentPath == null) continue

            val nameMatch = DEVICE_NAME_REGEX.matchEntire(rawLine)
            if (nameMatch != null) {
                currentName = nameMatch.groupValues[1]
                continue
            }

            val trimmed = rawLine.trim()
            if (trimmed.startsWith("KEY (0001):") || trimmed.contains("KEY_FINGERPRINT")) {
                currentHasKeys = true
            }
        }

        flushCurrent()
        return candidates.sortedWith(
            compareByDescending<InputDeviceCandidate> { it.score }
                .thenBy { it.path }
        )
    }
}
