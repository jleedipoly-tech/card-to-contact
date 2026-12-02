package com.lnk.cardscan

import org.junit.Assert.assertEquals
import org.junit.Test

class CardParserTest {
    private fun L(t: String, h: Int = 30) = CardParser.Line(t, h)

    /** 12-03 사용자 명함(HL Mando): +82 표기 전화, 두 줄 주소, 로고 회사명, 영문 부서. OCR 줄은 위→아래 순 */
    @Test
    fun hlMandoCard() {
        val c = CardParser.parse(listOf(
            L("Technology Innovation Center", 28),
            L("HL Mando", 80),
            L("HAECHIE", 28),
            L("www.himando.com", 30),
            L("팀장 / 책임연구원 / 공학박사", 34),
            L("이곤재", 56),
            L("M +82. 10. 6408. 7533", 34),
            L("T +82. 2. 6244. 3343", 34),
            L("F +82. 2. 6188. 3990", 34),
            L("경기도 성남시 분당구 판교로", 34),
            L("E gonjae.lee@hlcompany.com", 34),
            L("255번길 21 (13486)", 34),
        ))
        assertEquals("이곤재", c.name)
        assertEquals("HL Mando", c.company)
        assertEquals("Technology Innovation Center", c.department)
        assertEquals("010-6408-7533", c.mobile)
        assertEquals("02-6244-3343", c.phone)
        assertEquals("02-6188-3990", c.fax)
        assertEquals("gonjae.lee@hlcompany.com", c.email)
        assertEquals("경기도 성남시 분당구 판교로 255번길 21", c.address)
        assertEquals("13486", c.postalCode)
    }

    /** 영문 부서 바로 아래 대문자 줄은 부서에 붙인다 */
    @Test
    fun englishDepartmentWithSubLine() {
        val c = CardParser.parse(listOf(
            L("Technology Innovation Center", 28), L("HAECHIE", 28), L("홍길동", 50), L("010-1111-2222"),
        ))
        assertEquals("Technology Innovation Center HAECHIE", c.department)
    }

    /** 기존 형식의 국내 명함은 그대로 */
    @Test
    fun typicalKoreanCard() {
        val c = CardParser.parse(listOf(
            L("(주)엘앤케이디자인그룹", 40),
            L("설계팀", 28),
            L("홍길동 과장", 52),
            L("M. 010-1234-5678"),
            L("T. 02-123-4567  F. 02-123-4568"),
            L("서울특별시 강남구 테헤란로 123, 5층 (06234)"),
            L("hong@lnk.co.kr"),
        ))
        assertEquals("홍길동", c.name)
        assertEquals("과장", c.title)
        assertEquals("(주)엘앤케이디자인그룹", c.company)
        assertEquals("설계팀", c.department)
        assertEquals("010-1234-5678", c.mobile)
        assertEquals("02-123-4567", c.phone)
        assertEquals("02-123-4568", c.fax)
        assertEquals("06234", c.postalCode)
        assertEquals("서울특별시 강남구 테헤란로 123, 5층", c.address)
    }

    @Test
    fun phoneFormats() {
        assertEquals("010-6408-7533", CardParser.parse(listOf(L("+82 10 6408 7533"))).mobile)
        assertEquals("010-6408-7533", CardParser.parse(listOf(L("+82-10-6408-7533"))).mobile)
        assertEquals("02-6244-3343", CardParser.parse(listOf(L("Tel +82 (0)2 6244 3343"))).phone)
        assertEquals("031-123-4567", CardParser.parse(listOf(L("T. 031.123.4567"))).phone)
    }

    /** 회사 표시가 없어도 이름보다 작은 글자는 회사로 보지 않는다 */
    @Test
    fun noLogoNoCompany() {
        val c = CardParser.parse(listOf(L("김철수", 50), L("디자이너", 30), L("010-2222-3333")))
        assertEquals("", c.company)
    }
}
