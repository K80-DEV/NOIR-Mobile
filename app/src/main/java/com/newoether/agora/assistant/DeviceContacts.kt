package com.newoether.agora.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.newoether.agora.util.withAppLocale
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Finds the person the user means in the phone's contacts. */
internal class DeviceContacts(private val context: Context) {
    data class Contact(val name: String, val address: String, val type: String?, val mobile: Boolean = false, val id: Long = 0)

    sealed interface Resolved {
        /** [name] is empty if a number or address was given. */
        data class Address(val value: String, val name: String = "", val id: Long = 0) : Resolved
        data class Failed(val message: String) : Resolved
    }

    fun find(name: String): String {
        if (!mayRead()) return NO_CONTACTS
        val found = contacts(name)
        return if (found.isEmpty()) "No contact with that name." else describe(found)
    }

    private fun mayRead() =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Numbers first, then email addresses ([Contact.type] is null for those). */
    private fun contacts(name: String): List<Contact> = buildList {
        for (source in listOf(Phone.CONTENT_FILTER_URI, Email.CONTENT_FILTER_URI)) {
            val email = source == Email.CONTENT_FILTER_URI
            context.contentResolver.query(
                Uri.withAppendedPath(source, Uri.encode(name)),
                arrayOf(Phone.DISPLAY_NAME, Phone.DATA1, Phone.DATA2, Phone.CONTACT_ID), null, null, null,
            )?.use { rows ->
                while (rows.moveToNext() && size < MAX_CONTACTS) {
                    val address = rows.getString(1) ?: continue
                    val type = if (email) null else Phone.getTypeLabel(
                        context.withAppLocale("en").resources, rows.getInt(2), "other",
                    ).toString()
                    add(Contact(rows.getString(0).orEmpty(), address, type, !email && rows.getInt(2) == Phone.TYPE_MOBILE, rows.getLong(3)))
                }
            }
        }
    }

    private fun describe(found: List<Contact>) = JSONArray(
        found.map {
            JSONObject().put("name", it.name).put(if (it.type == null) "email" else "number", it.address)
                .putOpt("type", it.type)
        },
    ).toString()

    fun resolve(target: String, email: Boolean): Resolved {
        val wanted = target.trim()
        if (Regex("[+0-9 ()./*#-]{2,}").matches(wanted) || "@" in wanted) return Resolved.Address(wanted)
        if (!mayRead()) return Resolved.Failed(NO_CONTACTS)
        val found = contacts(wanted)
        val chosen = choose(found, wanted, email)
        return when {
            chosen != null -> Resolved.Address(chosen.address, chosen.name, chosen.id)
            found.isEmpty() -> Resolved.Failed("Error: no contact called \"$wanted\".")
            else -> Resolved.Failed(
                "Error: not clear which one is meant. Ask the user. Found: ${describe(found)}",
            )
        }
    }

    /** Whether somebody in the contacts has exactly this name. */
    fun isContact(name: String) = mayRead() && contacts(name).any { DeviceActions.plain(it.name) == DeviceActions.plain(name) }

    /** The entry that another app keeps for this contact, which opens their chat there. */
    fun appEntry(contact: Long, mimeType: String): Uri? {
        if (contact == 0L || !mayRead()) return null
        return context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?", arrayOf(contact.toString(), mimeType), null,
        )?.use { rows ->
            if (rows.moveToFirst()) Uri.withAppendedPath(ContactsContract.Data.CONTENT_URI, rows.getLong(0).toString()) else null
        }
    }

    /** "0171 123" as "+49171123", with the country of the SIM card. Null if it stays unclear. */
    fun international(number: String): String? {
        val digits = PhoneNumberUtils.normalizeNumber(number)
        if (digits.startsWith("+")) return digits
        if (digits.startsWith("00")) return "+" + digits.drop(2)
        val phone = context.getSystemService(TelephonyManager::class.java)
        val country = listOf(phone?.simCountryIso, phone?.networkCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() } ?: return null
        return PhoneNumberUtils.formatNumberToE164(digits, country.uppercase(Locale.ROOT))
    }

    internal companion object {
        private const val MAX_CONTACTS = 12
        private const val NO_CONTACTS = "Error: this app may not read contacts. The user can allow it in the " +
            "assistant's setup. A phone number works without that."

        /**
         * The one that is clearly meant: a single person, by their whole name or as the only one found,
         * and of several numbers the mobile one. Null if the user has to say.
         */
        fun choose(found: List<Contact>, wanted: String, email: Boolean): Contact? {
            val usable = found.filter { (it.type == null) == email }
            val exact = usable.filter { DeviceActions.plain(it.name) == DeviceActions.plain(wanted) }.ifEmpty { usable }
            if (exact.distinctBy { DeviceActions.plain(it.name) }.size != 1 || exact.map { it.id }.distinct().size != 1) return null
            fun List<Contact>.single() = distinctBy { if (email) it.address.lowercase(Locale.ROOT) else it.address.filter(Char::isDigit).takeLast(9) }
                .singleOrNull()
            return exact.single() ?: exact.filter { it.mobile }.single()
        }
    }
}
