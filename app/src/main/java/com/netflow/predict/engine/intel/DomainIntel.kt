package com.netflow.predict.engine.intel

/** Classifies hostnames (and well-known resolver IPs). STUB: replaced by the intel implementation. */
object DomainIntel {
    /** Thread-safe, allocation-light, usable without initialisation. Matches the longest known suffix. */
    fun classify(host: String?): DomainIntelInfo = DomainIntelInfo.UNKNOWN
}
