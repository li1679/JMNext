package com.par9uet.jm.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.GsonBuilder

class SecureStorage(
    context: Context,
    private val gson: Gson = GsonBuilder().create()
) {
    private val cryptoManager by lazy { CryptoManager() }
    val sharedPreferences: SharedPreferences by lazy {
        context.getSharedPreferences("jm-mobile-g-data", Context.MODE_PRIVATE)
    }

    fun <T> set(key: String, t: T) = setJson(key, gson.toJson(t))

    internal fun setJson(key: String, json: String) {
        sharedPreferences.edit {
            putString(key, cryptoManager.encrypt(json))
        }
    }

    fun <T> get(key: String, type: java.lang.reflect.Type): T? {
        return try {
            getString(key)?.let {
                gson.fromJson(it, type)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getString(key: String): String? {
        val json = sharedPreferences.getString(key, null)
        return try {
            json?.let {
                cryptoManager.decrypt(it)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun remove(key: String) {
        sharedPreferences.edit {
            remove(key)
        }
    }

    internal fun setTogether(vararg values: Pair<String, Any>) {
        val encrypted = values.map { (key, value) -> key to cryptoManager.encrypt(gson.toJson(value)) }
        sharedPreferences.edit { encrypted.forEach { (key, value) -> putString(key, value) } }
    }

    internal fun removeTogether(vararg keys: String) {
        sharedPreferences.edit { keys.forEach { remove(it) } }
    }
}
