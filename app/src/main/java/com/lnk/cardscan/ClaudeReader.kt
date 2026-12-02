package com.lnk.cardscan

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Claude API로 명함 사진을 읽는다 (설정에 API 키가 있을 때만 사용). */
object ClaudeReader {

    private const val PROMPT = """이 사진은 명함(한 장 또는 여러 장)입니다. 사진에 보이는 모든 명함을 각각 읽어 아래 JSON 형식으로만 답하세요. 설명이나 코드블록 없이 JSON만 출력합니다.
{"contacts":[{"name":"","family_name":"","given_name":"","company":"","department":"","title":"","mobile":"","phone":"","fax":"","email":"","website":"","postal_code":"","address":"","note":""}]}
규칙:
- 명함에 실제로 인쇄된 글자만 옮기고 추측하지 말 것. 없는 항목은 빈 문자열.
- name은 사람 이름(띄어쓰기 없이). family_name/given_name은 성과 이름으로 분리.
- 회사명은 (주)·㈜ 표기를 살려 정식 상호로. 영문 로고만 있으면 한글 상호를 우선.
- title은 직위·직책을 그대로(예: 소장/책임연구원).
- mobile은 010 등 휴대폰(M, H.P), phone은 대표/사무실(T, Tel), fax는 F, Fax. 하이픈 포함.
- address는 우편번호를 뺀 전체 주소, postal_code는 5자리 우편번호.
- note에는 업무분야·지정기관 같은 부가 문구를 짧게.
- 명함이 아니면 {"contacts":[]}."""

    fun read(jpeg: ByteArray, apiKey: String, model: String): List<CardContact> {
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", 2000)
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", JSONArray()
                    .put(JSONObject().apply {
                        put("type", "image")
                        put("source", JSONObject().apply {
                            put("type", "base64")
                            put("media_type", "image/jpeg")
                            put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                        })
                    })
                    .put(JSONObject().apply { put("type", "text"); put("text", PROMPT) }))
            }))
        }

        val conn = (URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 90_000
            doOutput = true
            setRequestProperty("content-type", "application/json")
            setRequestProperty("x-api-key", apiKey)
            setRequestProperty("anthropic-version", "2023-06-01")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text.take(200))
                throw RuntimeException("Claude API 오류 ($code): $msg")
            }
            val content = JSONObject(text).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val part = content.getJSONObject(i)
                if (part.optString("type") == "text") sb.append(part.optString("text"))
            }
            return parse(sb.toString())
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(answer: String): List<CardContact> {
        val start = answer.indexOf('{')
        val end = answer.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        val arr = JSONObject(answer.substring(start, end + 1)).optJSONArray("contacts") ?: return emptyList()
        val out = mutableListOf<CardContact>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            fun s(k: String) = o.optString(k, "").trim().let { if (it == "null") "" else it }
            val c = CardContact(
                name = s("name"), familyName = s("family_name"), givenName = s("given_name"),
                company = s("company"), department = s("department"), title = s("title"),
                mobile = s("mobile"), phone = s("phone"), fax = s("fax"), email = s("email"),
                website = s("website"), postalCode = s("postal_code"), address = s("address"), note = s("note"),
            )
            if (!c.isEmpty()) out += c
        }
        return out
    }
}
