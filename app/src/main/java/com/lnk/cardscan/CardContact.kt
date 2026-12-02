package com.lnk.cardscan

/** 명함 한 장에서 읽은 연락처 */
data class CardContact(
    var name: String = "",
    var familyName: String = "",
    var givenName: String = "",
    var company: String = "",
    var department: String = "",
    var title: String = "",
    var mobile: String = "",
    var phone: String = "",
    var fax: String = "",
    var email: String = "",
    var website: String = "",
    var postalCode: String = "",
    var address: String = "",
    var note: String = "",
) {
    fun isEmpty() = name.isBlank() && mobile.isBlank() && phone.isBlank() && email.isBlank()

    /** 성/이름 분리 (한국 이름 복성 처리) */
    fun splitName(): Pair<String, String> {
        if (familyName.isNotBlank() || givenName.isNotBlank()) return familyName.trim() to givenName.trim()
        val n = name.trim()
        if (Regex("^[가-힣]{2,5}$").matches(n)) {
            val fam = TWO_LETTER_SURNAMES.firstOrNull { n.length >= 4 && n.startsWith(it) } ?: n.substring(0, 1)
            return fam to n.substring(fam.length)
        }
        val parts = n.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size > 1) return parts.last() to parts.dropLast(1).joinToString(" ")
        return n to ""
    }

    fun toJson(): org.json.JSONObject = org.json.JSONObject().apply {
        put("name", name); put("familyName", familyName); put("givenName", givenName)
        put("company", company); put("department", department); put("title", title)
        put("mobile", mobile); put("phone", phone); put("fax", fax); put("email", email)
        put("website", website); put("postalCode", postalCode); put("address", address); put("note", note)
    }

    companion object {
        val TWO_LETTER_SURNAMES = listOf("남궁", "황보", "제갈", "선우", "독고", "사공", "서문", "동방", "을지")

        fun fromJson(o: org.json.JSONObject) = CardContact(
            name = o.optString("name"), familyName = o.optString("familyName"), givenName = o.optString("givenName"),
            company = o.optString("company"), department = o.optString("department"), title = o.optString("title"),
            mobile = o.optString("mobile"), phone = o.optString("phone"), fax = o.optString("fax"), email = o.optString("email"),
            website = o.optString("website"), postalCode = o.optString("postalCode"), address = o.optString("address"), note = o.optString("note"),
        )
    }
}
