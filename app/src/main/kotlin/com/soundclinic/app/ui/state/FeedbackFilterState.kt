package com.soundclinic.app.ui.state

import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity

/**
 * Filter criteria applied to diagnostic issues across the score canvas,
 * PDF overlay, and tabular issue list.
 */
data class FeedbackFilterState(
    val categoryFilter: IssueCategory? = null,
    val severityFilter: IssueSeverity? = null,
    val partFilter: String? = null
) {
    val isActive: Boolean
        get() = categoryFilter != null || severityFilter != null || !partFilter.isNullOrBlank()
}

/**
 * Filters and deterministically sorts [issues] by measure number, beat in measure,
 * severity (`CRITICAL` before `WARNING`), and issue ID.
 */
fun filterIssues(
    issues: List<ClinicIssue>,
    categoryFilter: IssueCategory? = null,
    severityFilter: IssueSeverity? = null,
    partFilter: String? = null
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
    filterState: FeedbackFilterState
): List<ClinicIssue> = filterIssues(
    issues = issues,
    categoryFilter = filterState.categoryFilter,
    severityFilter = filterState.severityFilter,
    partFilter = filterState.partFilter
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
