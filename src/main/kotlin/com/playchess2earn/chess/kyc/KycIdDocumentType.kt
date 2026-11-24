package com.playchess2earn.chess.kyc

/**
 * The kind of identity document a reviewer approved, as they read it off the
 * photograph (EG-844). Part of the document's fingerprint: a passport and an
 * identity card may share a number in some countries and are not the same
 * document.
 */
enum class KycIdDocumentType {
    PASSPORT,
    ID_CARD,
    DRIVING_LICENCE,
    RESIDENCE_PERMIT,
}
