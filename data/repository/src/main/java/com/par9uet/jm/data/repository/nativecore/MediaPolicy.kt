package com.par9uet.jm.data.repository.nativecore

object MediaPolicy {
    private class Rules {
        private val data = NativeCore.plan(args("kind" to "media_rules"))
        val capacity = data["capacity"].asLong
        val prefix = data["coverPrefix"].asString
        val suffix = data["coverSuffix"].asString
        val namespace = data["coverNamespace"].asString
        val coverTtl = data["coverTtl"].asLong
    }
    private val rules by lazy { Rules() }
    val capacity get() = rules.capacity

    fun cover(id: Int, host: String): String =
        host.trimEnd('/') + rules.prefix + id + rules.suffix

    fun coverKey(id: Int): String = rules.namespace + rules.prefix + id + rules.suffix

    fun avatar(name: String, host: String): String =
        NativeCore.plan(args("kind" to "avatar", "name" to name, "host" to host))["url"].asString

    data class Rule(val key: String, val maxAge: Long, val stale: Boolean)

    fun forUrl(url: String, diskKey: String? = null): Rule {
        // Only the cover builder supplies this key. Arbitrary URLs, avatars
        // and signed requests still go through the full native URL policy.
        if (diskKey != null && diskKey.startsWith(rules.namespace) && '?' !in url &&
            url.endsWith(diskKey.substring(rules.namespace.length))
        ) return Rule(diskKey, rules.coverTtl, true)
        val result = NativeCore.plan(args("kind" to "media_policy", "url" to url))
        return Rule(result["key"].asString, result["maxAge"].asLong, result["stale"].asBoolean)
    }
}
