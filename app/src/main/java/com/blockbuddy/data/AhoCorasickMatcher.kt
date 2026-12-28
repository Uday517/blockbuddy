package com.blockbuddy.data

import java.util.Locale

/**
 * Pure Kotlin single-pass Aho-Corasick multi-pattern string matcher.
 *
 * Scans an input string ONCE in O(n) time regardless of whether there are 50 or 5,000 patterns,
 * replacing O(n * k) repeated String.contains() loops on the DNS and Accessibility hot paths.
 */
class AhoCorasickMatcher(patterns: Array<String>) {

    private class Node {
        val next = IntArray(128) { -1 }
        var fail: Int = 0
        var isMatch: Boolean = false
    }

    private val nodes = ArrayList<Node>(256)

    init {
        nodes.add(Node()) // root = 0
        for (raw in patterns) {
            val p = raw.lowercase(Locale.ROOT)
            if (p.isEmpty()) continue
            var cur = 0
            for (i in p.indices) {
                val c = p[i].code
                if (c >= 128) continue
                var nxt = nodes[cur].next[c]
                if (nxt == -1) {
                    nxt = nodes.size
                    nodes.add(Node())
                    nodes[cur].next[c] = nxt
                }
                cur = nxt
            }
            nodes[cur].isMatch = true
        }

        // Build failure links via BFS
        val queue = ArrayDeque<Int>()
        val root = nodes[0]
        for (c in 0 until 128) {
            val child = root.next[c]
            if (child != -1) {
                nodes[child].fail = 0
                queue.add(child)
            } else {
                root.next[c] = 0
            }
        }

        while (queue.isNotEmpty()) {
            val u = queue.removeFirst()
            val uNode = nodes[u]
            val failNode = nodes[uNode.fail]
            if (failNode.isMatch) uNode.isMatch = true

            for (c in 0 until 128) {
                val v = uNode.next[c]
                if (v != -1) {
                    nodes[v].fail = failNode.next[c]
                    if (nodes[nodes[v].fail].isMatch) {
                        nodes[v].isMatch = true
                    }
                    queue.add(v)
                } else {
                    uNode.next[c] = failNode.next[c]
                }
            }
        }
    }

    /**
     * Returns true if [lowercaseInput] contains ANY registered pattern in a single O(n) pass
     * with ZERO heap allocations.
     */
    fun containsAny(lowercaseInput: String): Boolean {
        var state = 0
        val len = lowercaseInput.length
        for (i in 0 until len) {
            val code = lowercaseInput[i].code
            state = if (code < 128) nodes[state].next[code] else 0
            if (nodes[state].isMatch) return true
        }
        return false
    }
}
