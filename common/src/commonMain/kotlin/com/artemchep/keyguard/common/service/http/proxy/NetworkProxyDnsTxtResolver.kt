package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.util.dns.DnsLookupException
import com.artemchep.keyguard.util.dns.DnsTxtResolver

/** A DNS lookup was refused, because it would bypass the network proxy. */
class NetworkProxyDnsLookupException :
    DnsLookupException("DNS lookups are not available while a network proxy is set.")

/**
 * Refuses the lookups while a manual network proxy is in effect: the platform
 * resolver would query the DNS server directly, around the proxy.
 */
class NetworkProxyDnsTxtResolver(
    private val delegate: DnsTxtResolver,
    private val state: NetworkProxyState,
) : DnsTxtResolver {
    override suspend fun lookupTxt(name: String): List<String> {
        if (state.current()?.mode?.isManual == true) {
            throw NetworkProxyDnsLookupException()
        }
        return delegate.lookupTxt(name)
    }
}
