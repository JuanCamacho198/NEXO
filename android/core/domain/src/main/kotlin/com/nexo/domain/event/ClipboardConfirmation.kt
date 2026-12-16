package com.nexo.domain.event

object ClipboardConfirmation {
    private const val SYSTEM_CONFIRMS_FROM_SDK = 33

    fun appShouldConfirm(sdkInt: Int): Boolean = sdkInt < SYSTEM_CONFIRMS_FROM_SDK
}
