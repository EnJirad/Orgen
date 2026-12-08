package com.orqen.harness.model

/**
 * Natural workspace ordering for the file explorer: folders first, then case-insensitive name,
 * with a case-sensitive tie-breaker for determinism.
 *
 * Modification timestamps are intentionally ignored so the tree stays stable while freshness is
 * shown as a per-row indicator.
 */
object WorkspaceEntryOrder {

    val siblingComparator: Comparator<WorkspaceEntry> =
        compareByDescending<WorkspaceEntry> { it.isDirectory }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            .thenBy { it.name }

    /**
     * Sorts a flattened directory tree in pre-order (parent followed by its sorted descendants),
     * applying [siblingComparator] within every folder.
     */
    fun sortTree(entries: List<WorkspaceEntry>): List<WorkspaceEntry> {
        if (entries.isEmpty()) return emptyList()
        val childrenByParent = entries.groupBy { entry -> entry.path.substringBeforeLast('/', "") }
        return buildList(entries.size) {
            fun appendChildren(parentPath: String) {
                childrenByParent[parentPath].orEmpty().sortedWith(siblingComparator).forEach { entry ->
                    add(entry)
                    appendChildren(entry.path)
                }
            }
            appendChildren("")
        }
    }
}
