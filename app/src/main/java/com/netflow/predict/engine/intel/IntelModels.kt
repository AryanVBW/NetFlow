package com.netflow.predict.engine.intel

// ═════════════════════════════════════════════════════════════════════════════
//  Domain-intelligence models (shared contract — additive changes only).
// ═════════════════════════════════════════════════════════════════════════════

enum class DomainCategory {
    /** Ad networks, ad exchanges, ad measurement. */
    ADVERTISING,
    /** Analytics, telemetry, crash reporting, attribution (MMP), session replay. */
    ANALYTICS,
    /** Generative-AI / LLM services and APIs. */
    AI,
    /** OS and vendor platform services (Google Play services, OS updates, push, time, connectivity checks). */
    PLATFORM,
    /** Social networks and their APIs. */
    SOCIAL,
    /** Content delivery networks and static/media hosts. */
    CDN,
    /** Generic cloud hosting (could be anyone's backend). */
    CLOUD,
    /** Public DNS resolvers, DNS-over-HTTPS and DNS-over-TLS endpoints. */
    DNS,
    UNKNOWN;

    /** Ad and analytics domains are treated as trackers. */
    val isTracker: Boolean get() = this == ADVERTISING || this == ANALYTICS
}

data class DomainIntelInfo(
    val category: DomainCategory,
    /** Company operating the service, e.g. "Google", "Meta", "OpenAI". */
    val organization: String?,
    /** Specific product, e.g. "Firebase Analytics", "AppsFlyer", "ChatGPT API". */
    val service: String?,
) {
    companion object {
        val UNKNOWN = DomainIntelInfo(DomainCategory.UNKNOWN, organization = null, service = null)
    }
}
