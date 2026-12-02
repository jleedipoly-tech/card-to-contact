package com.lnk.cardscan

import android.content.ContentProviderOperation
import android.content.ContentUris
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
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.PhoneLookup
import android.provider.ContactsContract.RawContacts

/** 휴대폰 연락처(ContactsContract)에 직접 저장·덮어쓰기 */
object ContactSaver {

    data class Account(val type: String?, val name: String?, val label: String) {
        val key get() = "${type ?: ""}|${name ?: ""}"
    }

    /** 이미 있는 연락처 */
    data class Existing(val contactId: Long, val name: String, val matchedBy: String)

    /** 연락처 한 줄(Data 행) */
    private class Row(val mime: String, val values: List<Pair<String, Any?>>, val deleteWhere: String?, val deleteArgs: Array<String>)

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

    /**
     * 같은 사람이 이미 있는지: 휴대폰 번호 → 이메일 순으로 찾는다.
     * (회사 대표번호·팩스는 같은 회사 직원끼리 겹치므로 기준에서 제외)
     */
    fun findExisting(context: Context, c: CardContact): Existing? {
        val cr = context.contentResolver
        if (c.mobile.isNotBlank()) {
            val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(c.mobile.trim()))
            runCatching {
                cr.query(uri, arrayOf(PhoneLookup.CONTACT_ID, PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) return Existing(it.getLong(0), it.getString(1).orEmpty(), "휴대폰 번호")
                }
            }
        }
        if (c.email.isNotBlank()) {
            runCatching {
                cr.query(
                    Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, Data.DISPLAY_NAME),
                    "${Data.MIMETYPE}=? AND ${Email.ADDRESS}=? COLLATE NOCASE",
                    arrayOf(Email.CONTENT_ITEM_TYPE, c.email.trim()), null
                )?.use {
                    if (it.moveToFirst()) return Existing(it.getLong(0), it.getString(1).orEmpty(), "이메일")
                }
            }
        }
        return null
    }

    /** 명함 내용 → 저장할 행 목록 (비어 있는 항목은 만들지 않음 = 덮어쓸 때 기존 값 유지) */
    private fun rows(c: CardContact, photoJpeg: ByteArray?): List<Row> {
        val out = mutableListOf<Row>()
        val mime = Data.MIMETYPE
        fun all(m: String) = "$mime=?" to arrayOf(m)

        val (fam, giv) = c.splitName()
        val display = c.name.trim()
        if (display.isNotBlank()) {
            val (w, a) = all(StructuredName.CONTENT_ITEM_TYPE)
            out += Row(StructuredName.CONTENT_ITEM_TYPE, listOf(
                StructuredName.DISPLAY_NAME to display,
                StructuredName.FAMILY_NAME to fam.ifBlank { null },
                StructuredName.GIVEN_NAME to giv.ifBlank { null }), w, a)
        }

        fun phone(num: String, type: Int) {
            if (num.isBlank()) return
            out += Row(Phone.CONTENT_ITEM_TYPE, listOf(Phone.NUMBER to num.trim(), Phone.TYPE to type),
                "$mime=? AND (${Phone.TYPE}=? OR ${Phone.NUMBER}=?)",
                arrayOf(Phone.CONTENT_ITEM_TYPE, type.toString(), num.trim()))
        }
        phone(c.mobile, Phone.TYPE_MOBILE)
        phone(c.phone, Phone.TYPE_WORK)
        phone(c.fax, Phone.TYPE_FAX_WORK)

        if (c.email.isNotBlank()) {
            out += Row(Email.CONTENT_ITEM_TYPE, listOf(Email.ADDRESS to c.email.trim(), Email.TYPE to Email.TYPE_WORK),
                "$mime=? AND (${Email.TYPE}=? OR ${Email.ADDRESS}=? COLLATE NOCASE)",
                arrayOf(Email.CONTENT_ITEM_TYPE, Email.TYPE_WORK.toString(), c.email.trim()))
        }
        if (c.company.isNotBlank() || c.title.isNotBlank() || c.department.isNotBlank()) {
            val (w, a) = all(Organization.CONTENT_ITEM_TYPE)
            out += Row(Organization.CONTENT_ITEM_TYPE, listOf(
                Organization.COMPANY to c.company.trim().ifBlank { null },
                Organization.TITLE to c.title.trim().ifBlank { null },
                Organization.DEPARTMENT to c.department.trim().ifBlank { null },
                Organization.TYPE to Organization.TYPE_WORK), w, a)
        }
        if (c.address.isNotBlank() || c.postalCode.isNotBlank()) {
            val formatted = listOf(c.postalCode.trim(), c.address.trim()).filter { it.isNotEmpty() }.joinToString(" ")
            out += Row(StructuredPostal.CONTENT_ITEM_TYPE, listOf(
                StructuredPostal.FORMATTED_ADDRESS to formatted,
                StructuredPostal.STREET to c.address.trim().ifBlank { null },
                StructuredPostal.POSTCODE to c.postalCode.trim().ifBlank { null },
                StructuredPostal.TYPE to StructuredPostal.TYPE_WORK),
                "$mime=? AND ${StructuredPostal.TYPE}=?",
                arrayOf(StructuredPostal.CONTENT_ITEM_TYPE, StructuredPostal.TYPE_WORK.toString()))
        }
        if (c.website.isNotBlank()) {
            val url = c.website.trim().let { if (it.startsWith("http", true)) it else "https://$it" }
            out += Row(Website.CONTENT_ITEM_TYPE, listOf(Website.URL to url, Website.TYPE to Website.TYPE_WORK),
                "$mime=? AND (${Website.TYPE}=? OR ${Website.URL}=?)",
                arrayOf(Website.CONTENT_ITEM_TYPE, Website.TYPE_WORK.toString(), url))
        }
        if (c.note.isNotBlank()) {
            val (w, a) = all(Note.CONTENT_ITEM_TYPE)
            out += Row(Note.CONTENT_ITEM_TYPE, listOf(Note.NOTE to c.note.trim()), w, a)
        }
        if (photoJpeg != null) {
            val (w, a) = all(Photo.CONTENT_ITEM_TYPE)
            out += Row(Photo.CONTENT_ITEM_TYPE, listOf(Photo.PHOTO to photoJpeg), w, a)
        }
        return out
    }

    /** 새 연락처로 저장. 연락처 화면을 열 수 있는 Uri 반환 */
    fun save(context: Context, c: CardContact, account: Account, photoJpeg: ByteArray?): Uri? {
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, account.type)
            .withValue(RawContacts.ACCOUNT_NAME, account.name)
            .build()
        val list = rows(c, photoJpeg).toMutableList()
        if (list.none { it.mime == StructuredName.CONTENT_ITEM_TYPE }) {
            val display = c.company.ifBlank { c.email.ifBlank { c.mobile } }
            list.add(0, Row(StructuredName.CONTENT_ITEM_TYPE, listOf(StructuredName.DISPLAY_NAME to display), null, emptyArray()))
        }
        for (r in list) {
            val b = ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValue(Data.MIMETYPE, r.mime)
            r.values.forEach { (k, v) -> b.withValue(k, v) }
            ops += b.build()
        }
        val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        val rawUri = results.firstOrNull()?.uri ?: return null
        return RawContacts.getContactLookupUri(context.contentResolver, rawUri)
    }

    /**
     * 기존 연락처를 명함 내용으로 덮어쓴다.
     * 명함에 있는 항목만 교체하고, 명함에 없는 항목(집 전화, 생일 등)은 그대로 둔다.
     */
    fun overwrite(context: Context, contactId: Long, c: CardContact, photoJpeg: ByteArray?): Uri? {
        val cr = context.contentResolver
        val rawIds = mutableListOf<Long>()
        cr.query(
            RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE),
            "${RawContacts.CONTACT_ID}=? AND ${RawContacts.DELETED}=0", arrayOf(contactId.toString()), null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val type = cur.getString(1)
                if (type != null && type.contains("sim", ignoreCase = true)) continue
                rawIds += cur.getLong(0)
            }
        }
        if (rawIds.isEmpty()) throw IllegalStateException("기존 연락처를 찾을 수 없습니다")

        val list = rows(c, photoJpeg)
        val ops = ArrayList<ContentProviderOperation>()
        for (raw in rawIds) {
            for (r in list) {
                if (r.deleteWhere != null) {
                    ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                        .withSelection("${Data.RAW_CONTACT_ID}=? AND ${r.deleteWhere}", arrayOf(raw.toString()) + r.deleteArgs)
                        .build()
                }
            }
        }
        // 새 값은 첫 번째 원본 연락처에만 넣는다 (여러 계정에 중복으로 들어가지 않도록)
        val target = rawIds.first()
        for (r in list) {
            val b = ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValue(Data.RAW_CONTACT_ID, target)
                .withValue(Data.MIMETYPE, r.mime)
            r.values.forEach { (k, v) -> b.withValue(k, v) }
            ops += b.build()
        }
        cr.applyBatch(ContactsContract.AUTHORITY, ops)
        return Contacts.getLookupUri(cr, ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId))
    }
}
