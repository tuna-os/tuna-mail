package org.tunaos.mail.backend.session

/**
 * The saved sign-in of a native provider account (a Tuta or Proton session object, as the provider's SDK
 * serializes it), by account UUID.
 *
 * A session is a credential: it lives only here, encrypted, never in the account's settings or in a log.
 * Calls block on file I/O; call them off the main thread.
 */
interface TunaSessionStore {
    /** The session saved for [accountUuid], or null when there is none (or it can no longer be decrypted). */
    fun get(accountUuid: String): String?

    /** Saves [session] for [accountUuid], replacing any earlier one. */
    fun put(accountUuid: String, session: String)

    /**
     * Saves [session] for [accountUuid], as [put] does, and returns the session it replaced (null when there was none),
     * for an existing account that signed in again. The caller closes the replaced session on the server.
     */
    fun replace(accountUuid: String, session: String): String?

    /**
     * Saves [session] for [accountUuid] and records that it belongs to the provider of [serverType], so that removing
     * the account revokes it through that provider only. A store that cannot record the type just saves the session.
     */
    fun put(accountUuid: String, session: String, serverType: String) = put(accountUuid, session)

    /** As [replace], and records the [serverType] as [put] does. */
    fun replace(accountUuid: String, session: String, serverType: String): String? = replace(accountUuid, session)

    /**
     * The server type recorded with the session of [accountUuid]; null when there is no session or it was saved
     * without one (before the type was recorded), so the provider that owns it is unknown.
     */
    fun serverType(accountUuid: String): String? = null

    /** Forgets the session of [accountUuid]; nothing happens when there is none. */
    fun remove(accountUuid: String)

    /** The UUIDs of the accounts with a saved session. */
    fun accountUuids(): Set<String>
}
