package com.lnk.cardscan

/**
 * 기기 내장 OCR 결과(줄 목록)를 연락처 항목으로 나누는 규칙 기반 파서.
 * 글자 크기(줄 높이)가 가장 큰 2~4자 한글 줄을 이름으로 본다.
 */
object CardParser {

    data class Line(val text: String, val height: Int)

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")
    // 010-1234-5678, (02) 123-4567, +82 10 1234 5678, +82. 2. 6244. 3343 (국가번호 뒤 0 생략·점과 띄어쓰기 섞임)
    private val PHONE = Regex("(?:\\+\\s?82[\\s.)-]*(?:\\(0\\)\\s*)?\\(?0?|(?<!\\d)82[\\s.)-]+\\(?0?|\\(?0)\\d{1,2}\\)?[\\s.-]*\\d{3,4}[\\s.-]*\\d{4}(?!\\d)|(?<!\\d)1[5-9]\\d{2}[\\s.-]?\\d{4}(?!\\d)")
    private val WEB = Regex("(https?://\\S+)|(www\\.[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\S*)", RegexOption.IGNORE_CASE)
    private val POSTAL = Regex("(?<!\\d)\\d{5}(?!\\d)")
    private val REGION = Regex("(서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충청|충북|충남|전라|전북|전남|경상|경북|경남|제주)")
    private val ROAD = Regex("(로|길|동|읍|면|리)\\s*\\d")
    // 숫자 없이 끝나는 주소 첫 줄: "경기도 성남시 분당구 판교로"
    private val ADDR_HEAD = Regex("(시|군|구)\\s+\\S*(로|길|동|읍|면|리|대로)$|(시|군|구)\\s+\\S+(시|군|구)")
    // 이어지는 줄: "255번길 21 (13486)", "123-4 OO빌딩 5층", "(13486)"
    private val ADDR_CONT = Regex("^\\d+\\s*번?길|^\\d+(-\\d+)?(\\s|$)|번길|\\d+\\s*(호|층|번지)|빌딩|타워|센터|\\(\\s*\\d{5}\\s*\\)|^\\(?우?\\)?\\s*\\d{5}\\s*\\)?$|^\\(.*\\)$")
    private val COMPANY = Regex("\\(주\\)|㈜|주식회사|\\(유\\)|유한회사|\\(사\\)|㈔|재단법인|사단법인|co\\.|inc\\b|corp|ltd", RegexOption.IGNORE_CASE)
    private val FAX_LABEL = Regex("(^|[^a-z])f(ax)?\\s*[.:)]?\\s*$|팩스\\s*[.:)]?\\s*$")
    private val TITLES = listOf(
        "대표이사", "대표", "회장", "사장", "부사장", "전무", "상무", "이사", "감사", "본부장", "센터장", "소장", "원장",
        "실장", "팀장", "부장", "차장", "과장", "대리", "주임", "사원", "계장", "책임", "선임", "수석", "연구원",
        "매니저", "프로", "위원", "교수", "박사", "디자이너", "엔지니어", "건축사", "기술사", "변호사", "회계사", "세무사",
        "CEO", "CTO", "CFO", "COO", "Manager", "Director", "President", "Engineer", "Designer"
    )
    private val DEPT_END = Regex("(팀|부|실|본부|센터|연구소|사업부|그룹|파트|과)$")
    private val DEPT_EN = Regex("\\b(Center|Centre|Team|Division|Department|Dept\\.?|Lab|Laboratory|Office|Institute|Group|Headquarters|HQ|Unit)\\b", RegexOption.IGNORE_CASE)

    private fun hasTitle(s: String) = TITLES.any { s.contains(it, ignoreCase = true) }

    fun formatPhone(raw: String): String {
        var d = raw.filter { it.isDigit() }
        if (d.startsWith("82")) d = d.drop(2).let { if (it.startsWith("0")) it else "0$it" }   // +82 (0)2 … 도 처리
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

        // 2) 주소: 시·도로 시작하는 줄 + 이어지는 줄(번길·번지·호·층·건물명·우편번호).
        //    OCR 줄은 위→아래 순서라 왼쪽 열(전화·메일)이 사이에 끼므로, 이미 쓴 줄은 건너뛰고 가까운 3줄까지 본다.
        for (i in lines.indices) {
            if (i in used) continue
            val t = lines[i].text.trim()
            val hasNumber = t.any { it.isDigit() } && (ROAD.containsMatchIn(t) || t.contains("시 ") || t.contains("구 "))
            val startsAddr = REGION.containsMatchIn(t) && (hasNumber || ADDR_HEAD.containsMatchIn(t))
            if (!startsAddr || EMAIL.containsMatchIn(t) || PHONE.containsMatchIn(t)) continue
            var addr = t
            used += i
            var j = i + 1
            var looked = 0
            while (j < lines.size && looked < 3) {
                if (j in used) { j++; continue }
                val nt = lines[j].text.trim()
                looked++
                val cont = ADDR_CONT.containsMatchIn(nt) && nt.length < 40 &&
                    !EMAIL.containsMatchIn(nt) && !PHONE.containsMatchIn(nt) && !WEB.containsMatchIn(nt)
                if (!cont) break
                addr += " " + nt
                used += j
                j++
            }
            POSTAL.find(addr)?.let { c.postalCode = it.value }
            c.address = addr.replace(POSTAL, " ").replace("(우)", " ").replace("우)", " ")
                .replace(Regex("\\(\\s*\\)|\\[\\s*\\]"), " ")
                .trim(' ', ',', '.', '-', ':').replace(Regex("\\s+"), " ").trim()
            break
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
        // 6) 영문 부서 ("Technology Innovation Center" + 바로 아래 대문자 줄 "HAECHIE")
        if (c.department.isEmpty()) {
            for (i in lines.indices) {
                if (i in used) continue
                val t = lines[i].text.trim()
                if (t.length in 4..40 && DEPT_EN.containsMatchIn(t) && !t.any { it.isDigit() } && t.none { it in '가'..'힣' }) {
                    var d = t
                    used += i
                    val n = lines.getOrNull(i + 1)
                    if (n != null && (i + 1) !in used && Regex("^[A-Z][A-Z0-9&\\- ]{1,20}$").matches(n.text.trim())) {
                        d += " " + n.text.trim(); used += i + 1
                    }
                    c.department = d
                    break
                }
            }
        }

        // 7) 회사 표시((주)·주식회사 등)가 없을 때: 남은 줄 중 글자가 가장 큰 줄(대개 로고 글자)
        if (c.company.isEmpty()) {
            val nameH = bestH.coerceAtLeast(1)
            lines.withIndex()
                .filter { (i, l) ->
                    val t = l.text.trim()
                    i !in used && t.length in 2..30 && t.any { it.isLetter() } &&
                        !EMAIL.containsMatchIn(t) && !WEB.containsMatchIn(t) && !PHONE.containsMatchIn(t) &&
                        !hasTitle(t) && l.height >= nameH * 0.8
                }
                .maxByOrNull { it.value.height }
                ?.let { c.company = it.value.text.trim(); used += it.index }
        }
        return c
    }
}
