package com.lnk.cardscan

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private val app get() = applicationContext
    private val main = Handler(Looper.getMainLooper())

    private lateinit var cards: LinearLayout
    private lateinit var txtEmpty: TextView
    private lateinit var txtMode: TextView
    private lateinit var progressRow: View
    private lateinit var txtProgress: TextView
    private lateinit var spinner: Spinner
    private lateinit var chkPhoto: CheckBox
    private lateinit var btnSaveAll: MaterialButton
    private lateinit var btnClearSaved: MaterialButton

    private var accounts: List<ContactSaver.Account> = emptyList()
    private var pendingShot: Uri? = null

    /** 화면에 그려진 명함 카드 */
    private class CardViews(val root: View, val saveBtn: MaterialButton, val status: TextView)
    private val views = LinkedHashMap<String, CardViews>()
    private val storeListener: () -> Unit = { sync() }

    // 입력할 때마다 바로 파일에 쓰지 않고 잠깐 모았다가 저장
    private val persistTask = Runnable { CardStore.persist(app) }
    private fun schedulePersist() { main.removeCallbacks(persistTask); main.postDelayed(persistTask, 400) }

    // ---- 결과 콜백 ----
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingShot
        if (ok && uri != null) scan(listOf(uri))
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) scan(uris)
    }
    private var afterPermission: (() -> Unit)? = null
    private val askContacts = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) {
            loadAccounts()
            afterPermission?.invoke()
        } else {
            toast("연락처 권한이 있어야 저장할 수 있습니다. 설정 > 애플리케이션 > 명함 저장 > 권한에서 허용해 주세요.")
        }
        afterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        pendingShot = (savedInstanceState?.getString("shot") ?: prefs.getString("pending_shot", null))?.let(Uri::parse)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        cards = findViewById(R.id.cards)
        txtEmpty = findViewById(R.id.txtEmpty)
        txtMode = findViewById(R.id.txtMode)
        progressRow = findViewById(R.id.progressRow)
        txtProgress = findViewById(R.id.txtProgress)
        spinner = findViewById(R.id.spinnerAccount)
        chkPhoto = findViewById(R.id.chkPhoto)
        btnSaveAll = findViewById(R.id.btnSaveAll)
        btnClearSaved = findViewById(R.id.btnClearSaved)

        chkPhoto.isChecked = prefs.getBoolean("photo", true)
        chkPhoto.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("photo", v).apply() }

        findViewById<MaterialButton>(R.id.btnCamera).setOnClickListener { openCamera() }
        findViewById<MaterialButton>(R.id.btnGallery).setOnClickListener {
            pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        findViewById<MaterialButton>(R.id.btnSettings).setOnClickListener { showSettings() }
        btnSaveAll.setOnClickListener { withContactsPermission { saveAll() } }
        btnClearSaved.setOnClickListener { CardStore.removeSaved(app) }

        // 저장해 둔 명함 목록 복원 (화면 회전·앱 재시작 후에도 유지)
        CardStore.load(app)
        // 이전 화면에서 확인 창을 띄운 채 사라진 경우 '저장 중' 상태가 남지 않도록 정리
        CardStore.entries.forEach { it.saving = false }
        CardStore.listener = storeListener
        sync()

        updateMode()
        if (hasContactsPermission()) loadAccounts() else withContactsPermission { }

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShot?.let { outState.putString("shot", it.toString()) }
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(persistTask)
        CardStore.persist(app)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (CardStore.listener === storeListener) CardStore.listener = null
    }

    @Suppress("DEPRECATION")
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.toList() ?: emptyList()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            intent.action = null
            scan(uris)
        }
    }

    // ---- 촬영 ----
    private fun openCamera() {
        val dir = File(cacheDir, "shots").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val file = File(dir, "card_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        pendingShot = uri
        prefs.edit().putString("pending_shot", uri.toString()).apply()
        try {
            takePicture.launch(uri)
        } catch (e: Exception) {
            toast("카메라 앱을 열 수 없습니다.")
        }
    }

    // ---- 인식 ----
    private fun updateMode() {
        val key = prefs.getString("api_key", "").orEmpty()
        txtMode.text = if (key.isNotBlank())
            "인식 방식: Claude AI (${prefs.getString("model", DEFAULT_MODEL)}) · 실패 시 기기 내장 인식"
        else
            "인식 방식: 기기 내장 (오프라인·무료) · 설정에서 Claude API 키를 넣으면 더 정확해집니다"
    }

    private fun scan(uris: List<Uri>) {
        val key = prefs.getString("api_key", "").orEmpty().trim()
        val model = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        CardStore.scan(app, uris, key, model, chkPhoto.isChecked)
    }

    // ---- 화면 갱신 (CardStore 내용을 그대로 그림) ----
    private fun sync() {
        val busy = CardStore.busyText
        progressRow.visibility = if (busy != null) View.VISIBLE else View.GONE
        txtProgress.text = busy ?: ""

        val ids = CardStore.entries.map { it.id }.toSet()
        views.keys.filter { it !in ids }.forEach { id -> views.remove(id)?.let { cards.removeView(it.root) } }
        CardStore.entries.forEachIndexed { idx, e ->
            val cv = views[e.id] ?: buildCard(e).also { views[e.id] = it; cards.addView(it.root, idx.coerceAtMost(cards.childCount)) }
            renderState(e, cv)
        }
        txtEmpty.visibility = if (CardStore.entries.isEmpty()) View.VISIBLE else View.GONE
        btnSaveAll.visibility = if (CardStore.entries.count { !it.saved } >= 2) View.VISIBLE else View.GONE
        btnClearSaved.visibility = if (CardStore.entries.any { it.saved }) View.VISIBLE else View.GONE
    }

    private fun renderState(e: CardStore.Entry, cv: CardViews) {
        if (e.saved) {
            cv.saveBtn.text = "연락처 열기"
            cv.saveBtn.isEnabled = e.lookup != null
            cv.saveBtn.setOnClickListener { e.lookup?.let { openContact(Uri.parse(it)) } }
            cv.status.visibility = View.VISIBLE
            cv.status.text = e.savedLabel
        } else {
            cv.saveBtn.text = if (e.saving) "저장 중…" else "연락처에 저장"
            cv.saveBtn.isEnabled = !e.saving
            cv.saveBtn.setOnClickListener { withContactsPermission { saveOne(e) } }
            cv.status.visibility = View.GONE
        }
    }

    private data class Field(val label: String, val type: Int, val read: (CardContact) -> String, val write: (CardContact, String) -> Unit, val multi: Boolean = false)

    private val fields = listOf(
        Field("이름", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME, { it.name }, { c, v -> c.name = v; c.familyName = ""; c.givenName = "" }),
        Field("회사", InputType.TYPE_CLASS_TEXT, { it.company }, { c, v -> c.company = v }),
        Field("부서", InputType.TYPE_CLASS_TEXT, { it.department }, { c, v -> c.department = v }),
        Field("직함", InputType.TYPE_CLASS_TEXT, { it.title }, { c, v -> c.title = v }),
        Field("휴대폰", InputType.TYPE_CLASS_PHONE, { it.mobile }, { c, v -> c.mobile = v }),
        Field("회사 전화", InputType.TYPE_CLASS_PHONE, { it.phone }, { c, v -> c.phone = v }),
        Field("팩스", InputType.TYPE_CLASS_PHONE, { it.fax }, { c, v -> c.fax = v }),
        Field("이메일", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, { it.email }, { c, v -> c.email = v }),
        Field("웹사이트", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, { it.website }, { c, v -> c.website = v }),
        Field("우편번호", InputType.TYPE_CLASS_NUMBER, { it.postalCode }, { c, v -> c.postalCode = v }),
        Field("주소", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, { it.address }, { c, v -> c.address = v }, true),
        Field("메모", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, { it.note }, { c, v -> c.note = v }, true),
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildCard(e: CardStore.Entry): CardViews {
        val c = e.contact
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
            radius = dp(16).toFloat()
            strokeWidth = dp(1)
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }
        card.addView(box)

        val head = TextView(this).apply { textSize = 20f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        fun refreshHead() { head.text = listOf(c.name.ifBlank { "(이름 없음)" }, c.title).filter { it.isNotBlank() }.joinToString("  ·  ") }
        refreshHead()
        box.addView(head)

        for (f in fields) {
            val til = TextInputLayout(this).apply {
                hint = f.label
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            }
            val et = TextInputEditText(til.context).apply {
                inputType = f.type
                setText(f.read(c))
                if (!f.multi) maxLines = 1
                // 같은 id의 칸이 여러 카드에 생기지 않도록 자동 상태 저장은 끄고, CardStore가 값을 보관
                isSaveEnabled = false
                doAfterChanged { v ->
                    if (v != f.read(c)) {
                        f.write(c, v)
                        schedulePersist()
                        if (f.label == "이름" || f.label == "직함") refreshHead()
                    }
                }
            }
            til.addView(et)
            box.addView(til)
        }

        val status = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, 0); visibility = View.GONE }
        box.addView(status)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        val save = MaterialButton(this).apply {
            text = "연락처에 저장"
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        }
        val remove = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "삭제"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)).apply { marginStart = dp(8) }
            setOnClickListener { CardStore.remove(app, e) }
        }
        row.addView(save); row.addView(remove)
        box.addView(row)
        return CardViews(card, save, status)
    }

    private fun TextInputEditText.doAfterChanged(block: (String) -> Unit) {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { block(s?.toString().orEmpty()) }
        })
    }

    // ---- 저장 ----
    private fun hasContactsPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun withContactsPermission(action: () -> Unit) {
        if (hasContactsPermission()) { action(); return }
        afterPermission = action
        askContacts.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
    }

    private fun loadAccounts() {
        CardStore.io.execute {
            val list = ContactSaver.accounts(app)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                accounts = list
                spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list.map { it.label })
                val savedKey = prefs.getString("account", null)
                val idx = list.indexOfFirst { it.key == savedKey }.takeIf { it >= 0 } ?: 0
                spinner.setSelection(idx)
                spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        accounts.getOrNull(pos)?.let { prefs.edit().putString("account", it.key).apply() }
                    }
                    override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                }
            }
        }
    }

    private fun currentAccount(): ContactSaver.Account =
        accounts.getOrNull(spinner.selectedItemPosition) ?: ContactSaver.Account(null, null, "휴대전화 (기본)")

    /** 저장 버튼: 기존 연락처가 있으면 덮어쓸지 묻는다 */
    private fun saveOne(e: CardStore.Entry, onDone: (() -> Unit)? = null) {
        if (e.saved || e.saving) { onDone?.invoke(); return }
        val c = e.contact
        if (c.name.isBlank() && c.mobile.isBlank() && c.email.isBlank() && c.phone.isBlank()) {
            toast("이름이나 전화번호를 입력해 주세요."); onDone?.invoke(); return
        }
        main.removeCallbacks(persistTask); CardStore.persist(app)
        e.saving = true; sync()
        CardStore.io.execute {
            val existing = ContactSaver.findExisting(app, c)
            runOnUiThread {
                if (existing == null) { write(e, null, onDone); return@runOnUiThread }
                if (isFinishing || isDestroyed) { e.saving = false; CardStore.notifyChanged(); return@runOnUiThread }
                val who = existing.name.ifBlank { "이름 없음" }
                MaterialAlertDialogBuilder(this)
                    .setTitle("이미 있는 연락처")
                    .setMessage("'$who' 연락처가 이미 있습니다 (${existing.matchedBy} 일치).\n\n" +
                        "덮어쓰기: 명함에 있는 항목(이름·회사·직함·휴대폰·회사전화·팩스·이메일·주소 등)만 새 내용으로 바꾸고, " +
                        "집 전화·생일처럼 명함에 없는 항목은 그대로 둡니다.")
                    .setPositiveButton("덮어쓰기") { _, _ -> write(e, existing, onDone) }
                    .setNeutralButton("새로 저장") { _, _ -> write(e, null, onDone) }
                    .setNegativeButton("취소") { _, _ -> e.saving = false; sync(); onDone?.invoke() }
                    .setOnCancelListener { e.saving = false; sync(); onDone?.invoke() }
                    .show()
            }
        }
    }

    private fun write(e: CardStore.Entry, existing: ContactSaver.Existing?, onDone: (() -> Unit)?) {
        val account = currentAccount()
        val withPhoto = chkPhoto.isChecked
        e.saving = true
        CardStore.io.execute {
            val photo = if (withPhoto) CardStore.photoBytes(e) else null
            val result = runCatching {
                if (existing != null) ContactSaver.overwrite(app, existing.contactId, e.contact, photo)
                else ContactSaver.save(app, e.contact, account, photo)
            }
            main.post {
                e.saving = false
                result.onSuccess { lookup ->
                    val name = e.contact.name.ifBlank { "연락처" }
                    val label = if (existing != null) "✓ 기존 연락처 '${existing.name}'에 덮어씀" else "✓ ${account.label}에 저장됨"
                    CardStore.markSaved(app, e, label, lookup)
                    if (onDone == null) Toast.makeText(app, if (existing != null) "$name 연락처를 업데이트했습니다" else "$name 저장 완료", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    CardStore.notifyChanged()
                    Toast.makeText(app, "저장 실패: ${it.message}", Toast.LENGTH_LONG).show()
                }
                onDone?.invoke()
            }
        }
    }

    private fun saveAll() {
        val pending = CardStore.entries.filter { !it.saved && !it.saving }
        if (pending.isEmpty()) return
        var i = 0
        fun next() {
            if (i >= pending.size) { toast("모든 명함 처리 완료"); return }
            saveOne(pending[i++]) { next() }
        }
        next()
    }

    private fun openContact(uri: Uri) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { toast("연락처 앱을 열 수 없습니다.") }
    }

    // ---- 설정 ----
    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val info = TextView(this).apply {
            text = "Claude API 키를 넣으면 사진을 Claude가 직접 읽어 이름·직함·주소를 더 정확하게 나눕니다. 비워 두면 기기 안에서만 처리합니다(무료·오프라인). 키는 console.anthropic.com에서 발급하며 사용량만큼 요금이 나옵니다."
            textSize = 14f
        }
        val keyTil = TextInputLayout(this).apply { hint = "Claude API 키 (sk-ant-…)"; endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE }
        val keyEt = TextInputEditText(keyTil.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
        }
        keyTil.addView(keyEt)
        val modelTil = TextInputLayout(this).apply { hint = "모델" }
        val modelEt = TextInputEditText(modelTil.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.getString("model", DEFAULT_MODEL))
        }
        modelTil.addView(modelEt)
        box.addView(info); box.addView(keyTil); box.addView(modelTil)
        MaterialAlertDialogBuilder(this)
            .setTitle("인식 설정")
            .setView(box)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장") { _, _ ->
                prefs.edit()
                    .putString("api_key", keyEt.text?.toString()?.trim().orEmpty())
                    .putString("model", modelEt.text?.toString()?.trim().orEmpty().ifBlank { DEFAULT_MODEL })
                    .apply()
                updateMode()
            }
            .show()
    }

    private fun toast(t: String) = Toast.makeText(app, t, Toast.LENGTH_LONG).show()

    companion object {
        const val DEFAULT_MODEL = "claude-haiku-5-5"
    }
}
