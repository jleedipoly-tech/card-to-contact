package com.lnk.cardscan

import android.content.ContentProviderOperation
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.PhoneLookup
import android.provider.ContactsContract.RawContacts

/** 휴대폰 연락처(ContactsContract)에 직접 저장 */
object ContactSaver {

    data class Account(val type: String?, val name: String?, val label: String) {
        val key get() = "${type ?: ""}|${name ?: ""}"
    }

    private fun labelFor(type: String?, name: String?): String = when {
        type == null -> "휴대전화 (기본)"
        type == "com.google" -> "Google · $name"
        type == "vnd.sec.contact.phone" -> "휴대전화 (삼성)"
        type == "com.osp.app.signin" -> "삼성 계정 · $name"
        else -> "$name ($type)"
    }

    /** 기존 연락처들이 쓰는 저장 계정 목록 (SIM 제외) */
    fun accounts(context: Context): List<Account> {
        val set = LinkedHashMap<String, Account>()
        runCatching {
            context.contentResolver.query(
                RawContacts.CONTENT_URI,
                arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
                "${RawContacts.DELETED}=0", null, null
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val type = cur.getString(0)
                    val name = cur.getString(1)
                    if (type != null && type.contains("sim", ignoreCase = true)) continue
                    val a = Account(type, name, labelFor(type, name))
                    set.putIfAbsent(a.key, a)
                }
            }
        }
        val list = set.values.sortedBy {
            when (it.type) { "com.google" -> 0; "vnd.sec.contact.phone" -> 1; null -> 2; else -> 3 }
        }.toMutableList()
        if (list.none { it.type == null || it.type == "vnd.sec.contact.phone" }) list += Account(null, null, labelFor(null, null))
        return list
    }

    /** 같은 번호로 이미 저장된 사람 이름 */
    fun findExisting(context: Context, number: String): String? {
        if (number.isBlank()) return null
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
    }

    /** 저장 후 연락처 화면을 열 수 있는 Uri 반환 */
    fun save(context: Context, c: CardContact, account: Account, photoJpeg: ByteArray?): Uri? {
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, account.type)
            .withValue(RawContacts.ACCOUNT_NAME, account.name)
            .build()

        fun row(mime: String, vararg kv: Pair<String, Any?>) {
            val b = ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValue(Data.MIMETYPE, mime)
            kv.forEach { (k, v) -> b.withValue(k, v) }
            ops += b.build()
        }

        val (fam, giv) = c.splitName()
        val display = c.name.ifBlank { c.company.ifBlank { c.email } }
        row(StructuredName.CONTENT_ITEM_TYPE,
            StructuredName.DISPLAY_NAME to display,
            StructuredName.FAMILY_NAME to fam.ifBlank { null },
            StructuredName.GIVEN_NAME to giv.ifBlank { null })

        if (c.mobile.isNotBlank()) row(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER to c.mobile.trim(), Phone.TYPE to Phone.TYPE_MOBILE)
        if (c.phone.isNotBlank()) row(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER to c.phone.trim(), Phone.TYPE to Phone.TYPE_WORK)
        if (c.fax.isNotBlank()) row(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER to c.fax.trim(), Phone.TYPE to Phone.TYPE_FAX_WORK)
        if (c.email.isNotBlank()) row(Email.CONTENT_ITEM_TYPE, Email.ADDRESS to c.email.trim(), Email.TYPE to Email.TYPE_WORK)
        if (c.company.isNotBlank() || c.title.isNotBlank() || c.department.isNotBlank()) {
            row(Organization.CONTENT_ITEM_TYPE,
                Organization.COMPANY to c.company.trim().ifBlank { null },
                Organization.TITLE to c.title.trim().ifBlank { null },
                Organization.DEPARTMENT to c.department.trim().ifBlank { null },
                Organization.TYPE to Organization.TYPE_WORK)
        }
        if (c.address.isNotBlank() || c.postalCode.isNotBlank()) {
            val formatted = listOf(c.postalCode.trim(), c.address.trim()).filter { it.isNotEmpty() }.joinToString(" ")
            row(StructuredPostal.CONTENT_ITEM_TYPE,
                StructuredPostal.FORMATTED_ADDRESS to formatted,
                StructuredPostal.STREET to c.address.trim().ifBlank { null },
                StructuredPostal.POSTCODE to c.postalCode.trim().ifBlank { null },
                StructuredPostal.TYPE to StructuredPostal.TYPE_WORK)
        }
        if (c.website.isNotBlank()) {
            val url = c.website.trim().let { if (it.startsWith("http", true)) it else "https://$it" }
            row(Website.CONTENT_ITEM_TYPE, Website.URL to url, Website.TYPE to Website.TYPE_WORK)
        }
        if (c.note.isNotBlank()) row(Note.CONTENT_ITEM_TYPE, Note.NOTE to c.note.trim())
        if (photoJpeg != null) row(Photo.CONTENT_ITEM_TYPE, Photo.PHOTO to photoJpeg)

        val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        val rawUri = results.firstOrNull()?.uri ?: return null
        return RawContacts.getContactLookupUri(context.contentResolver, rawUri)
    }
}
