package io.github.erikfrish.herdline.ui.places

import io.github.erikfrish.herdline.data.Node

/**
 * What tells each attached host apart from another with its title:
 * `user@address` (`:port` off 22) and ` · session` off `default`, and
 * ` · 2`, ` · 3`… for further saved copies of the same server; null for a
 * host whose title no other attached host has.
 */
private fun hostQualifiers(nodes: List<Node>): Map<String, String?> {
    val shared = nodes.groupingBy { it.title }.eachCount()
    val seen = mutableMapOf<Pair<String, String?>, Int>()
    return nodes.associate { node ->
        val qualifier = if ((shared[node.title] ?: 0) < 2) {
            null
        } else {
            listOfNotNull(node.destination, node.session.takeIf { it != "default" }).joinToString(" · ")
        }
        val copy = seen.merge(node.title to qualifier, 1, Int::plus) ?: 1
        node.id to if (copy > 1) listOfNotNull(qualifier, "$copy").joinToString(" · ") else qualifier
    }
}

/**
 * The menu header of each attached host: its title, and when another attached
 * host has the same title, ` · ` and what tells them apart ([hostQualifiers]),
 * so two hosts called `lab` read apart.
 */
fun hostLabels(nodes: List<Node>): Map<String, String> {
    val qualifiers = hostQualifiers(nodes)
    return nodes.associate { node -> node.id to listOfNotNull(node.title, qualifiers[node.id]).joinToString(" · ") }
}
