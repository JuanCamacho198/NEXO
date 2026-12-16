package com.nexo.domain.model

const val FINISH_PROMPT_PERCENT = 99f

/** The "finished it? rate it" card shows the first time a book reaches its end, never again. */
fun shouldShowFinishPrompt(
    progressPercent: Float,
    alreadyPrompted: Boolean,
): Boolean = !alreadyPrompted && progressPercent >= FINISH_PROMPT_PERCENT
