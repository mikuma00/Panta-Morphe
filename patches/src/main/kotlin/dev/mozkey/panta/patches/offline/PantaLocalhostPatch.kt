package dev.mozkey.panta.patches.offline

import com.akshaykadam.pixelboard.patches.gboard.shared.childElements
import com.akshaykadam.pixelboard.patches.gboard.shared.setAndroidAttribute
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD
import com.akshaykadam.pixelboard.patches.shared.resourcePatch

/**
 * "Tablet only" mode (mi's choice, 2026-12-27): keep the INTERNET permission so the AI
 * button can reach Tarkh on 127.0.0.1:8080, but forbid cleartext HTTP everywhere except
 * 127.0.0.1 via a network security config.
 *
 * Honest limit: a network security config only governs cleartext and trust anchors for
 * stacks that honour it (HttpURLConnection and friends). It CANNOT whitelist destinations:
 * HTTPS to Google servers stays technically possible for Gboard's own code. The only OS-level
 * way to block every socket is removing the INTERNET permission (Panta Offline Mode), which
 * also blocks localhost. This patch therefore reduces, but does not eliminate, egress.
 * Pair it with turning the stock AI writing tools off (the Tarkh button replaces them).
 */
internal val pantaLocalhostResourcePatch = resourcePatch(
    description = "Allow cleartext HTTP only to 127.0.0.1 (Tarkh on this tablet); " +
        "forbid cleartext everywhere else.",
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    finalize {
        val config = get("res/xml/panta_network_security_config.xml", false)
        config.parentFile?.mkdirs()
        config.writeText(
            """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">127.0.0.1</domain>
    </domain-config>
</network-security-config>
""",
        )
        document("AndroidManifest.xml").use { manifestDocument ->
            val application = manifestDocument.documentElement
                .childElements("application").firstOrNull()
                ?: error("Could not find <application> in AndroidManifest.xml")
            application.setAndroidAttribute(
                "networkSecurityConfig",
                "@xml/panta_network_security_config",
            )
            application.setAndroidAttribute("usesCleartextTraffic", "false")
        }
    }
}
