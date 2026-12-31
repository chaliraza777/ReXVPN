package com.rex.vpn

import android.content.Context

/**
 * The flag of a config, by one rule for the list, the Switch window and the notification:
 * 1. its own name, 2. the country of its server's address, and when that address is only Cloudflare's CDN:
 * 3. the country of the other configs of the same subscription that go to the server itself, 4. the country seen at the other end
 * while this config was connected, 5. a cloud. A locked config has only its name.
 * Nothing is asked here: only what is saved ([Store.geoCache]) is read.
 */
class Flags(private val c: Context, private val all: () -> List<Profile>) {
    private val hosts = HashMap<String, String?>()
    private val groups = HashMap<String, String?>()

    @Synchronized fun code(p: Profile, n: Node?): String? {
        Geo.codeFromName(n?.name)?.let { return it }
        if (n == null || n.locked || Lock.isLockedLink(p.link)) return null
        val h = n.frontAddr.trim().ifEmpty { return null }
        val code = host(h)
        if (code == null && n.type in Node.TUNNELS) return Geo.normCode(Store.exitCode(c, p.id))   // a tunnel domain has no address of its own
        return if (code != Geo.CDN) code else sibling(p.group) ?: Geo.normCode(Store.exitCode(c, p.id)) ?: Geo.CDN
    }

    private fun host(h: String): String? {
        if (hosts.containsKey(h)) return hosts[h]
        return (if (Geo.isCloudflare(h)) Geo.CDN else Store.geoCache(c, h)?.code).also { hosts[h] = it }
    }

    /** Only a subscription is one server; when its direct configs stand in several countries they say nothing about this one. */
    private fun sibling(group: String): String? {
        if (groups.containsKey(group)) return groups[group]
        val r = if (Store.groups(c).none { it.id == group && it.url.isNotEmpty() }) null else
            one(all().filter { it.group == group }.map { p -> val n = p.node; if (n == null || n.locked || Lock.isLockedLink(p.link)) null else host(n.frontAddr.trim())?.takeIf { it != Geo.CDN }?.let { Geo.codeFromName(n.name) ?: it } })
        groups[group] = r
        return r
    }

    /** A lookup came back. */
    @Synchronized fun put(h: String, code: String?) { hosts[h] = code; groups.clear() }

    companion object {
        /** The one country they agree on, null = none or several. Pure, tested. */
        internal fun one(l: List<String?>): String? = l.filterNotNull().distinct().singleOrNull()
    }
}
