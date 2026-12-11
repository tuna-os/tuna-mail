package org.tunaos.mail.backend.session

/** Where one native provider account's session comes from, and where the provider's changes to it go. */
interface TunaSessionSource {
    /** The account's session object as its SDK serializes it, or null when it has none and must sign in again. */
    fun current(): String?

    /** Saves a session the provider renewed. */
    fun save(session: String)

    /** The provider refused the session for good (revoked or expired): forget it. */
    fun invalidate()
}
