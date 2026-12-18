package com.soundclinic.app.ui.state

import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.ScorePart

/**
 * Filter criteria applied to diagnostic issues across the score canvas,
 * PDF overlay, and tabular issue list.
 */
data class FeedbackFilterState(
    val categoryFilter: IssueCategory? = null,
    val severityFilter: IssueSeverity? = null,
    val partFilter: String? = null,
    val unresolvedOnly: Boolean = false
) {
    val isActive: Boolean
        get() = categoryFilter != null ||
            severityFilter != null ||
            !partFilter.isNullOrBlank() ||
            unresolvedOnly
}

/**
 * Filters and deterministically sorts [issues] by measure number, beat in measure,
 * severity (`CRITICAL` before `WARNING`), and issue ID.
 */
fun filterIssues(
    issues: List<ClinicIssue>,
    categoryFilter: IssueCategory? = null,
    severityFilter: IssueSeverity? = null,
    partFilter: String? = null,
    unresolvedOnly: Boolean = false,
    resolvedIssueIds: Set<String> = emptySet()
): List<ClinicIssue> {
    val normalizedPart = partFilter?.trim()?.takeIf { it.isNotEmpty() }
    return issues
        .asSequence()
        .filter { issue ->
            categoryFilter == null || issue.category == categoryFilter
        }
        .filter { issue ->
            severityFilter == null || issue.severity == severityFilter
        }
        .filter { issue ->
            if (normalizedPart == null) {
                true
            } else {
                issue.attributedParts.any { part ->
                    part.equals(normalizedPart, ignoreCase = true)
                }
            }
        }
        .filter { issue ->
            !unresolvedOnly || issue.id !in resolvedIssueIds
        }
        .sortedWith(
            compareBy<ClinicIssue>(
                { it.measureNumber },
                { it.beatInMeasure },
                { if (it.severity == IssueSeverity.CRITICAL) 0 else 1 },
                { it.id }
            )
        )
        .toList()
}

/** Convenience overload accepting [FeedbackFilterState]. */
fun filterIssues(
    issues: List<ClinicIssue>,
    filterState: FeedbackFilterState,
    resolvedIssueIds: Set<String> = emptySet()
): List<ClinicIssue> = filterIssues(
    issues = issues,
    categoryFilter = filterState.categoryFilter,
    severityFilter = filterState.severityFilter,
    partFilter = filterState.partFilter,
    unresolvedOnly = filterState.unresolvedOnly,
    resolvedIssueIds = resolvedIssueIds
)

/**
 * Collects distinct attributed part names appearing in [issues] in stable display order.
 */
fun extractAttributedPartNames(issues: List<ClinicIssue>): List<String> {
    val seen = LinkedHashSet<String>()
    for (issue in issues) {
        for (part in issue.attributedParts) {
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) {
                seen.add(trimmed)
            }
        }
    }
    return seen.toList()
}

/**
 * Derives part filter chip labels in exact [scoreParts] score order (e.g. `Lead` through `Bass`),
 * appending any extra attributed part names not found in [scoreParts], and falling back to
 * [extractAttributedPartNames] when [scoreParts] is empty (e.g. audio-only mode).
 */
fun extractOrderedPartFilterNames(
    issues: List<ClinicIssue>,
    scoreParts: List<ScorePart>
): List<String> {
    if (scoreParts.isEmpty()) {
        return extractAttributedPartNames(issues)
    }

    val ordered = ArrayList<String>(scoreParts.size)
    val seenLower = HashSet<String>()
    val aliasLower = HashSet<String>()

    for (part in scoreParts) {
        val canonical = part.name.trim()
        if (canonical.isNotEmpty() && seenLower.add(canonical.lowercase())) {
            ordered.add(canonical)
        }
        val shortTrim = part.shortName.trim()
        if (shortTrim.isNotEmpty()) aliasLower.add(shortTrim.lowercase())
        val idTrim = part.id.trim()
        if (idTrim.isNotEmpty()) aliasLower.add(idTrim.lowercase())
    }

    for (attr in extractAttributedPartNames(issues)) {
        val key = attr.lowercase()
        if (key !in seenLower && key !in aliasLower) {
            seenLower.add(key)
            ordered.add(attr)
        }
    }

    return ordered
}
