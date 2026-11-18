package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.util.sanitiseUploadFileName

/** The longest photo name kept, in characters; a name is a label for the owner, not a payload. */
const val MAX_KYC_FILE_NAME_LENGTH = 120

/** A document photo's name as it is stored and shown back; see [sanitiseUploadFileName]. */
fun sanitiseKycFileName(raw: String?): String? = sanitiseUploadFileName(raw, MAX_KYC_FILE_NAME_LENGTH)
