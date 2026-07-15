package com.masync.app.calls

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract

/**
 * Resolves a raw phone number to a display name via the ContactsContract
 * PhoneLookup content provider. READ_CONTACTS is required.
 */
object ContactLookup {
    private val cache = LinkedHashMap<String, String?>(64, 0.75f, true)

    @Synchronized
    fun resolve(context: Context, number: String): String? {
        val normalized = number.trim()
        if (normalized.isEmpty()) return null
        cache[normalized]?.let { return it }
        val name = lookupName(context, normalized)
        cache[normalized] = name
        return name
    }

    private fun lookupName(context: Context, number: String): String? {
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            android.util.Log.w("masync", "ContactLookup failed for $number: $e")
            null
        }
    }

    @Synchronized
    fun clearCache() = cache.clear()
}
