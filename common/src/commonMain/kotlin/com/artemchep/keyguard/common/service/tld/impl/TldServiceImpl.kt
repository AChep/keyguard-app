package com.artemchep.keyguard.common.service.tld.impl

import arrow.core.partially1
import com.artemchep.keyguard.build.FileHashes
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.measure
import com.artemchep.keyguard.common.io.sharedSoftRef
import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postDebug
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.util.io.useLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

private const val PREFIX_EXCEPTION = "!"

class TldServiceImpl(
    private val textService: TextService,
    private val logRepository: LogRepository,
) : TldService {
    companion object {
        private const val TAG = "TldService"
    }

    override val version: String
        get() = FileHashes.public_suffix_list

    private val dataIo = ::loadTld
        .partially1(textService)
        .measure { duration, node ->
            logRepository.postDebug(TAG) {
                val totalCount = node.descendantCount()
                "Loaded TLD tree in $duration, and it has $totalCount leaves."
            }
        }
        .sharedSoftRef(TAG)

    override fun getDomainName(
        host: String,
    ): IO<String> = ioEffect {
        dataIo.bind().domainOrNull(host) ?: host
    }

    override fun getDomainNameOrNull(
        host: String,
    ): IO<String?> = ioEffect {
        dataIo.bind().domainOrNull(host)
    }

    private fun Node.domainOrNull(host: String): String? {
        val normalizedHost = host.trim().lowercase()
        val start = findDomainStart(normalizedHost)
        return if (start >= 0 && start < normalizedHost.length) normalizedHost.substring(start) else null
    }
}

private class Node(
    var leaf: Boolean = false,
    var exception: Boolean = false,
) {
    private var children: HashMap<String, Node>? = null

    val hasChildren: Boolean get() = children != null

    fun findChild(key: String): Node? = children?.get(key)

    fun getOrCreateChild(key: String): Node {
        val children = children
            ?: HashMap<String, Node>(2).also { this.children = it }
        return children.getOrPut(key) { Node() }
    }

    fun descendantCount(): Int {
        val children = children
            ?: return 0
        return children
            .values
            .fold(children.size) { count, child ->
                count + child.descendantCount()
            }
    }
}

/**
 * Loads a TLD list from a local resource file into a
 * hash-tree for more compact footprint & faster search.
 */
private suspend fun loadTld(
    textService: TextService,
) = withContext(Dispatchers.IO) {
    textService
        .readFromResources(FileResource.publicSuffixList)
        .useLines { lines ->
            val root = Node()
            lines.forEach { line ->
                val rule = line.trim()
                if (rule.isNotEmpty() && !rule.startsWith("//")) {
                    root.append(rule)
                }
            }
            root
        }
}

private fun Node.findDomainStart(host: String): Int {
    var node = this
    var labelEnd = host.length
    var fallbackStart = -1

    while (true) {
        val separator = host.lastIndexOf(
            char = '.',
            startIndex = labelEnd - 1,
        )
        val labelStart = separator + 1

        if (node.leaf) {
            // This node remains the prevailing rule if a deeper path fails.
            // The current label is therefore the registrable label to retain.
            if (!node.hasChildren) return labelStart
            fallbackStart = labelStart
        }

        val key = host.substring(labelStart, labelEnd)
        node = node.findChild(key)
            ?: node.findChild("*")
            ?: return fallbackStart

        if (node.exception) {
            // An exception removes its leftmost label from the public suffix,
            // so that label becomes the registrable label in the result.
            return labelStart
        }

        if (separator < 0) {
            return if (node.leaf) {
                0
            } else {
                fallbackStart
            }
        }

        labelEnd = separator
    }
}

// Insert labels from the suffix inwards without creating a reversed
// list and a sublist per label. A rule can also be a parent of other rules.
private fun Node.append(rule: String) {
    val isException = rule.startsWith(PREFIX_EXCEPTION)
    val first = if (isException) PREFIX_EXCEPTION.length else 0
    var end = rule.length
    var node = this
    do {
        val separator = rule.lastIndexOf('.', end - 1)
        val start = if (separator >= 0) separator + 1 else first
        node = node.getOrCreateChild(rule.substring(start, end))
        end = separator
    } while (end >= first)

    if (isException) {
        node.exception = true
    } else {
        node.leaf = true
    }
}
