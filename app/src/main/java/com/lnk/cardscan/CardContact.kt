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

    companion object {
        val TWO_LETTER_SURNAMES = listOf("남궁", "황보", "제갈", "선우", "독고", "사공", "서문", "동방", "을지")
    }
}
