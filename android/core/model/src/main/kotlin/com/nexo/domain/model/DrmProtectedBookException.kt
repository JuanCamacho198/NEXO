package com.nexo.domain.model

/**
 * Signals that a book file (for example, a DRM-encrypted MOBI, AZW3, or PRC
 * container) cannot be converted or imported because it is protected by DRM.
 */
class DrmProtectedBookException(
    message: String = "This book is protected by DRM and cannot be imported",
) : Exception(message)
