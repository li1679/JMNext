package com.par9uet.jm.data.storage

/** The native core owns the JSON format; this adapter only seals and opens it. */
class HistorySearchStorage(private val secureStorage: SecureStorage) {
    private companion object {
        const val KEY = "historySearch"
    }

    fun read(): String = secureStorage.getString(KEY) ?: "[]"
    fun write(json: String) = secureStorage.setJson(KEY, json)
    fun remove() = secureStorage.remove(KEY)
}
