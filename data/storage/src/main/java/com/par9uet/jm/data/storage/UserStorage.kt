package com.par9uet.jm.data.storage

import com.google.gson.JsonObject
import com.par9uet.jm.core.model.User

/** The snapshot owner and saved session change together, before observers reload the home feed. */
class UserStorage(private val storage: SecureStorage) {
    private companion object {
        const val USER = "user"
        const val SESSION = "jm-source-session"
    }

    private var current: User? = null

    @Synchronized
    fun get(): User = current ?: (storage.get<User>(USER, User::class.java) ?: User.create())
        .also { current = it }

    @Synchronized
    fun session(): JsonObject? = storage.get(SESSION, JsonObject::class.java)

    @Synchronized
    fun save(user: User, session: JsonObject) {
        current = user
        try {
            storage.setTogether(USER to user, SESSION to session)
        } catch (e: Exception) {
            // Keep the authenticated identity for this process, not a stale
            // account on the next start if the keystore refused persistence.
            storage.removeTogether(USER, SESSION)
            throw e
        }
    }

    @Synchronized
    fun remove() {
        current = User.create()
        storage.removeTogether(USER, SESSION)
    }
}
