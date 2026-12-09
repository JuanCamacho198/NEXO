package com.nexo.presentation.tour

import androidx.annotation.StringRes

data class TourStep(
    val targetId: String,
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
)

data class TourDefinition(
    val id: String,
    val steps: List<TourStep>,
)

enum class TourEvent { NEXT, SKIP, SAMPLE_BOOK }

/** One count metric of docs/guided-tours.md ▸ Métricas; `step` is 1-based. */
data class TourMetric(
    val name: String,
    val tourId: String,
    val step: Int,
) {
    val tags: Map<String, String>
        get() = mapOf("tour" to tourId, "step" to step.toString(), "platform" to PLATFORM)

    companion object {
        const val STEP_VIEWED = "tour_step_viewed"
        const val COMPLETED = "tour_completed"
        const val SKIPPED = "tour_skipped"
        private const val PLATFORM = "android"
    }
}

/** Pure step machine of a running tour. Skipping counts as completed (it never shows again). */
data class TourState(
    val tour: TourDefinition,
    val stepIndex: Int = 0,
    val finished: Boolean = false,
) {
    val step: TourStep get() = tour.steps[stepIndex]
    val stepNumber: Int get() = stepIndex + 1
    val isLastStep: Boolean get() = stepIndex == tour.steps.lastIndex

    fun viewedMetric(): TourMetric = TourMetric(TourMetric.STEP_VIEWED, tour.id, stepNumber)

    /** @return the next state and the metric the transition emits, if any. */
    fun reduce(event: TourEvent): Pair<TourState, TourMetric?> {
        if (finished) return this to null
        return when (event) {
            TourEvent.NEXT ->
                if (isLastStep) {
                    copy(finished = true) to TourMetric(TourMetric.COMPLETED, tour.id, stepNumber)
                } else {
                    copy(stepIndex = stepIndex + 1) to null
                }
            TourEvent.SKIP -> copy(finished = true) to TourMetric(TourMetric.SKIPPED, tour.id, stepNumber)
            TourEvent.SAMPLE_BOOK -> copy(finished = true) to TourMetric(TourMetric.COMPLETED, tour.id, stepNumber)
        }
    }
}
