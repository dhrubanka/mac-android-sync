package com.masync.app.contacts

import android.content.Context
import android.provider.ContactsContract
import com.masync.app.MasyncApp
import com.masync.app.codec.ContactEntry
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter

/**
 * Handles [ContactList] requests from the Mac and replies with [ContactListResult].
 * Requires READ_CONTACTS permission.
 */
object ContactsProvider {

    fun lookup(env: Envelope) {
        val ctx = MasyncApp.instance
        val query = env.payload.query?.trim() ?: ""
        val list = try { fetchContacts(ctx, query) } catch (e: Exception) {
            android.util.Log.e("masync", "fetchContacts failed: $e")
            emptyList()
        }
        val p = Payload(contacts = list)
        DeviceRouter.sendTo(env.deviceId, Envelope.make(Envelope.CONTACT_LIST_RESULT, MasyncApp.identity.deviceId, payload = p))
    }

    private fun fetchContacts(ctx: Context, query: String): List<ContactEntry> {
        val result = mutableListOf<ContactEntry>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null, null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY + " COLLATE NOCASE ASC"
        )?.use { c ->
            val idxId = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val idxName = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
            val idxNorm = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
            val idxNum = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (c.moveToNext()) {
                val id = c.getString(idxId)
                val name = c.getString(idxName)
                val number = c.getString(idxNorm).takeIf { it.isNotEmpty() } ?: c.getString(idxNum)
                if (name != null && number != null) {
                    result.add(ContactEntry(id = id, name = name, number = number))
                }
            }
        }
        val filtered = if (query.isEmpty()) result else {
            result.filter { it.name.contains(query, ignoreCase = true) || it.number.contains(query) }
        }
        return filtered.distinctBy { it.id + it.number }.take(200)
    }
}
