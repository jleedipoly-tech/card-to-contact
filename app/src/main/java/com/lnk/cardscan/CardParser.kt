package com.lnk.cardscan

/**
 * 기기 내장 OCR 결과(줄 목록)를 연락처 항목으로 나누는 규칙 기반 파서.
 * 글자 크기(줄 높이)가 가장 큰 2~4자 한글 줄을 이름으로 본다.
 */
object CardParser {

    data class Line(val text: String, val height: Int)

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")
    private val PHONE = Regex("(\\+?82[\\s.)-]*)?\\(?0\\d{1,2}\\)?[\\s.-]?\\d{3,4}[\\s.-]?\\d{4}|(?<!\\d)1[5-9]\\d{2}[\\s.-]?\\d{4}(?!\\d)")
    private val WEB = Regex("(https?://\\S+)|(www\\.[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\S*)", RegexOption.IGNORE_CASE)
    private val POSTAL = Regex("(?<!\\d)\\d{5}(?!\\d)")
    private val REGION = Regex("(서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충청|충북|충남|전라|전북|전남|경상|경북|경남|제주)")
    private val ROAD = Regex("(로|길|동|읍|면|리)\\s*\\d")
    private val COMPANY = Regex("\\(주\\)|㈜|주식회사|\\(유\\)|유한회사|\\(사\\)|㈔|재단법인|사단법인|co\\.|inc\\b|corp|ltd", RegexOption.IGNORE_CASE)
    private val FAX_LABEL = Regex("(^|[^a-z])f(ax)?\\s*[.:)]?\\s*$|팩스\\s*[.:)]?\\s*$")
    private val TITLES = listOf(
        "대표이사", "대표", "회장", "사장", "부사장", "전무", "상무", "이사", "감사", "본부장", "센터장", "소장", "원장",
        "실장", "팀장", "부장", "차장", "과장", "대리", "주임", "사원", "계장", "책임", "선임", "수석", "연구원",
        "매니저", "프로", "위원", "교수", "박사", "디자이너", "엔지니어", "건축사", "기술사", "변호사", "회계사", "세무사",
        "CEO", "CTO", "CFO", "COO", "Manager", "Director", "President", "Engineer", "Designer"
    )
    private val DEPT_END = Regex("(팀|부|실|본부|센터|연구소|사업부|그룹|파트|과)$")

    private fun hasTitle(s: String) = TITLES.any { s.contains(it, ignoreCase = true) }

    fun formatPhone(raw: String): String {
        var d = raw.filter { it.isDigit() }
        if (d.startsWith("82")) d = "0" + d.drop(2)
        return when {
            d.startsWith("02") && d.length == 9 -> "${d.take(2)}-${d.substring(2, 5)}-${d.takeLast(4)}"
            d.startsWith("02") && d.length == 10 -> "${d.take(2)}-${d.substring(2, 6)}-${d.takeLast(4)}"
            d.length == 11 -> "${d.take(3)}-${d.substring(3, 7)}-${d.takeLast(4)}"
            d.length == 10 -> "${d.take(3)}-${d.substring(3, 6)}-${d.takeLast(4)}"
            d.length == 8 -> "${d.take(4)}-${d.takeLast(4)}"
            else -> raw.trim()
        }
    }

    fun parse(lines: List<Line>): CardContact {
        val c = CardContact()
        val used = mutableSetOf<Int>()

        // 1) 이메일·웹·전화
        lines.forEachIndexed { i, l ->
            val t = l.text
            EMAIL.find(t)?.let { if (c.email.isEmpty()) c.email = it.value; used += i }
            val tNoMail = EMAIL.replace(t, " ")
            WEB.find(tNoMail)?.let { if (c.website.isEmpty()) c.website = it.value.trimEnd('.', ','); used += i }

            var last = 0
            for (m in PHONE.findAll(t)) {
                val prefix = t.substring(last, m.range.first).lowercase().trim()
                last = m.range.last + 1
                val num = formatPhone(m.value)
                val digits = num.filter { it.isDigit() }
                when {
                    FAX_LABEL.containsMatchIn(prefix) -> if (c.fax.isEmpty()) c.fax = num
                    digits.startsWith("01") -> if (c.mobile.isEmpty()) c.mobile = num
                    else -> if (c.phone.isEmpty()) c.phone = num else if (c.fax.isEmpty() && prefix.contains("f")) c.fax = num
                }
                used += i
            }
        }

        // 2) 주소 (+ 다음 줄이 호수·건물명이면 이어붙임)
        for (i in lines.indices) {
            if (i in used) continue
            val t = lines[i].text
            if (REGION.containsMatchIn(t) && t.any { it.isDigit() } && (ROAD.containsMatchIn(t) || t.contains("시 ") || t.contains("구 "))) {
                var addr = t
                val next = lines.getOrNull(i + 1)
                if (next != null && (i + 1) !in used && Regex("(\\d+\\s*호|\\d+\\s*층|빌딩|센터|타워|\\))").containsMatchIn(next.text)
                    && !EMAIL.containsMatchIn(next.text) && !PHONE.containsMatchIn(next.text) && next.text.length < 30) {
                    addr += " " + next.text
                    used += i + 1
                }
                POSTAL.find(addr)?.let { c.postalCode = it.value }
                c.address = addr.replace(POSTAL, " ").replace("(우)", " ").replace("우)", " ")
                    .trim(' ', ',', '.', '-', ':').replace(Regex("\\s+"), " ")
                used += i
                break
            }
        }
        if (c.postalCode.isEmpty()) {
            lines.forEachIndexed { i, l -> if (i !in used && Regex("^\\(?우?\\)?\\s*\\d{5}\\s*$").matches(l.text.trim())) { c.postalCode = POSTAL.find(l.text)!!.value; used += i } }
        }

        // 3) 회사 (표시가 여러 번이면 가장 긴 줄)
        lines.withIndex().filter { it.index !in used && COMPANY.containsMatchIn(it.value.text) }
            .maxWithOrNull(compareBy<IndexedValue<Line>>({ it.value.text.length }, { it.index }))?.let { c.company = it.value.text.trim(); used += it.index }

        // 4) 이름 (가장 큰 글자의 2~4자 한글, 같은 줄의 직함 분리)
        var best: Pair<Int, String>? = null
        var bestH = -1
        var bestTitle = ""
        lines.forEachIndexed { i, l ->
            if (i in used) return@forEachIndexed
            val tokens = l.text.trim().split(Regex("[\\s/|·]+")).filter { it.isNotEmpty() }
            val titleTokens = tokens.filter { hasTitle(it) }
            val rest = tokens.filterNot { hasTitle(it) }.joinToString("")
            if (Regex("^[가-힣]{2,4}$").matches(rest) && l.height > bestH) {
                best = i to rest; bestH = l.height; bestTitle = titleTokens.joinToString(" ")
            }
        }
        best?.let { (i, n) -> c.name = n; used += i; if (bestTitle.isNotEmpty()) c.title = bestTitle }

        // 5) 직함·부서
        lines.forEachIndexed { i, l ->
            if (i in used) return@forEachIndexed
            val t = l.text.trim()
            if (c.title.isEmpty() && hasTitle(t) && t.length <= 25 && !t.any { it.isDigit() }) {
                c.title = t; used += i
            } else if (c.department.isEmpty() && t.length <= 20 && DEPT_END.containsMatchIn(t) && !t.any { it.isDigit() } && !Regex("부설|지정|인증|등록|전문").containsMatchIn(t)) {
                c.department = t; used += i
            }
        }
        return c
    }
}
