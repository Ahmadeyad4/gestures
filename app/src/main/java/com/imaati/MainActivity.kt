package com.imaati

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.Gravity
import android.view.View
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * إيماءاتي — point with the index finger (or flick a fist open / move
 * a palm) at the front camera to flip in other apps. The home screen
 * stays clean: flip status and start/stop, the trial, and the chosen
 * mode's how-to. Everything else lives in settings groups with icons
 * (gesture mode, flipping, permissions and tile, updates); back from
 * a group returns to the group list first. Plain Views, Arabic RTL.
 */
class MainActivity : Activity(), LifecycleOwner {

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
        get() = registry

    // Permission rows
    private var cameraStatusView: TextView? = null
    private var cameraBtn: Button? = null
    private var accessibilityStatusView: TextView? = null
    private var accessibilityBtn: Button? = null
    private var notificationsStatusView: TextView? = null
    private var notificationsBtn: Button? = null

    // Trial mode
    private var trialBtn: Button? = null
    private var trialContainer: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var trialStatusView: TextView? = null
    private var trialOn = false
    private var trialAnalyzer: HandAnalyzer? = null
    private var trialProvider: ProcessCameraProvider? = null
    private val trialGate = GestureGate()
    private val trialPalmDetector = PalmSwipeDetector()
    private val trialFlickDetector = FistFlickDetector()
    private var instructionsView: TextView? = null
    @Volatile private var trialFiredUntil = 0L

    // Flip mode
    private var runBtn: Button? = null
    private var runStatusView: TextView? = null

    // Settings
    private var holdValueView: TextView? = null

    // Screens: home, the settings group list, and one screen per
    // group. All built once and shown/hidden, so every setting keeps
    // its view and saved value; back walks group -> list -> home.
    private enum class Screen { HOME, SETTINGS, MODE, FLIP, PERMISSIONS, UPDATES }
    private val screens = mutableMapOf<Screen, LinearLayout>()
    private var currentScreen = Screen.HOME
    private var scrollView: ScrollView? = null

    // In-app update state, same pattern as the owner's other apps:
    // the partial download lives in filesDir and resume sends a
    // Range request continuing from the saved byte count.
    private var updateStatusView: TextView? = null
    private var updateProgressView: ProgressBar? = null
    private var checkUpdateBtn: Button? = null
    private var downloadUpdateBtn: Button? = null
    private var pauseUpdateBtn: Button? = null
    private var installUpdateBtn: Button? = null
    private var latestTag: String? = null
    private var latestNumber: Long = 0L
    private var latestApkUrl: String? = null
    private var latestApkSize: Long = -1L
    @Volatile private var downloading = false
    @Volatile private var pauseRequested = false
    @Volatile private var downloadConn: HttpURLConnection? = null
    private var checkingUpdate = false
    private var pendingInstall = false
    // Automatic updates: handled once per app open (saved across
    // rotation), never resumes a download the user paused by hand in
    // this same open, and only opens the installer while foreground.
    private var autoHandledThisOpen = false
    private var pendingAutostart = false
    private var autoPausedNumber = 0L
    private var downloadStartedByAuto = false
    private var isForeground = false

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshStatuses()
            // Keeps update buttons honest after rotation mid-download,
            // when the download thread belongs to the old instance.
            refreshUpdateButtons()
            pollHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingAutostart = intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        autoHandledThisOpen =
            savedInstanceState?.getBoolean(STATE_AUTO_HANDLED, false) ?: false
        setContentView(buildUi())
        refreshStatuses()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                OnBackInvokedCallback { if (!handleBack()) finish() }
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    /** Back from a settings group goes to the group list first. */
    private fun handleBack(): Boolean = when (currentScreen) {
        Screen.MODE, Screen.FLIP, Screen.PERMISSIONS, Screen.UPDATES -> {
            showScreen(Screen.SETTINGS)
            true
        }
        Screen.SETTINGS -> {
            showScreen(Screen.HOME)
            true
        }
        Screen.HOME -> false
    }

    private fun showScreen(screen: Screen) {
        currentScreen = screen
        for ((key, view) in screens) {
            view.visibility = if (key == screen) View.VISIBLE else View.GONE
        }
        scrollView?.scrollTo(0, 0)
        refreshStatuses()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_AUTO_HANDLED, autoHandledThisOpen)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true) {
            pendingAutostart = true
        }
    }

    override fun onStart() {
        super.onStart()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        isForeground = true
        refreshStatuses()
        pollHandler.post(pollRunnable)
        if (pendingInstall && canInstallPackages()) {
            pendingInstall = false
            openInstaller()
        } else if (pendingInstall) {
            setUpdateStatus(
                "ما انسمح بالتثبيت بعد. اضغط «تثبيت التحديث» واسمح لإيماءاتي من الشاشة اللي تفتح."
            )
        }
        refreshUpdateButtons()
        maybeAutoUpdate()
    }

    override fun onPause() {
        isForeground = false
        pollHandler.removeCallbacks(pollRunnable)
        // Leaving the app ends the trial: its camera must not fight
        // the flip-mode service for the front camera.
        if (trialOn) stopTrial()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        if (trialOn) stopTrial()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatuses()
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val root = column()

        // Home: one job only — flip status and start/stop, the
        // trial, and the chosen mode's how-to. No switches here.
        val home = screenColumn()
        home.addView(text("إيماءاتي", 28f, bold = true))
        instructionsView = text("", 16f).apply { setPadding(0, dp(6), 0, 0) }
        home.addView(instructionsView)
        updateInstructions()
        home.addView(text(
            "الخصوصية: التعرف على إيدك يصير على هاتفك نفسه. التصوير ما ينحفظ " +
                "ولا يروح لأي مكان، والكاميرا تشتغل بس من تشغّل التجربة أو وضع التقليب.",
            13f
        ).apply {
            setTextColor(Color.GRAY)
            setPadding(0, dp(6), 0, 0)
        })
        addRunSection(home)
        addTrialSection(home)
        home.addView(button("⚙️ الإعدادات") { showScreen(Screen.SETTINGS) })
        screens[Screen.HOME] = home
        root.addView(home)

        // Settings: groups with icons; tapping one opens only its
        // contents, and back returns here first.
        val settings = screenColumn()
        settings.addView(text("⚙️ الإعدادات", 24f, bold = true))
        settings.addView(groupButton(
            "☝️ نمط الإيماء",
            "اختيار النمط، عكس الاتجاه، مدة الثبات"
        ) { showScreen(Screen.MODE) })
        settings.addView(groupButton(
            "📳 التقليب",
            "الاهتزاز عند التقليب"
        ) { showScreen(Screen.FLIP) })
        settings.addView(groupButton(
            "🔐 الصلاحيات والستارة",
            "الكاميرا، إمكانية الوصول، الإشعارات، بلاطة الستارة"
        ) { showScreen(Screen.PERMISSIONS) })
        settings.addView(groupButton(
            "⬇️ التحديثات",
            "الرقم التسلسلي، التحديث التلقائي، الفحص اليدوي"
        ) { showScreen(Screen.UPDATES) })
        screens[Screen.SETTINGS] = settings
        root.addView(settings)

        val mode = groupScreen("☝️ نمط الإيماء")
        addModeGroup(mode)
        screens[Screen.MODE] = mode
        root.addView(mode)

        val flip = groupScreen("📳 التقليب")
        addFlipGroup(flip)
        screens[Screen.FLIP] = flip
        root.addView(flip)

        val permissions = groupScreen("🔐 الصلاحيات والستارة")
        addPermissionsSection(permissions)
        addTileSection(permissions)
        screens[Screen.PERMISSIONS] = permissions
        root.addView(permissions)

        val updates = groupScreen("⬇️ التحديثات")
        addUpdateSection(updates)
        screens[Screen.UPDATES] = updates
        root.addView(updates)

        showScreen(Screen.HOME)
        val scroller = scroll(root)
        scrollView = scroller
        return scroller
    }

    private fun screenColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** A settings group screen: back to the list, then its title. */
    private fun groupScreen(title: String): LinearLayout {
        val group = screenColumn()
        group.addView(button("رجوع للإعدادات") { showScreen(Screen.SETTINGS) })
        group.addView(text(title, 24f, bold = true).apply {
            setPadding(0, dp(16), 0, 0)
        })
        return group
    }

    private fun groupButton(
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        text = "$title\n$subtitle"
        textSize = 17f
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        setOnClickListener { onClick() }
    }

    private fun sectionTitle(root: LinearLayout, title: String) {
        root.addView(text(title, 20f, bold = true).apply {
            setPadding(0, dp(28), 0, dp(4))
        })
    }

    private fun explanation(root: LinearLayout, s: String) {
        root.addView(text(s, 13f).apply {
            setTextColor(Color.GRAY)
            setPadding(0, dp(2), 0, 0)
        })
    }

    private fun addPermissionsSection(root: LinearLayout) {
        cameraStatusView = text("", 16f).apply { setPadding(0, dp(16), 0, 0) }
        root.addView(cameraStatusView)
        explanation(root, "حتى الكاميرا الأمامية تشوف إشارتك. بدونها ما يشتغل شي.")
        cameraBtn = button("منح صلاحية الكاميرا") {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
        root.addView(cameraBtn)

        accessibilityStatusView = text("", 16f).apply { setPadding(0, dp(16), 0, 0) }
        root.addView(accessibilityStatusView)
        explanation(
            root,
            "حتى يكدر يسحب بالشاشة بغير تطبيقات. الخدمة تسحب بس، ما تقرأ محتوى الشاشة. " +
                "من الشاشة اللي تفتح: التطبيقات المثبتة ← إيماءاتي ← تشغيل. " +
                "إذا طلعلك «الإعدادات المقيدة»: معلومات التطبيق ← ⋮ ← السماح بالإعدادات المقيدة، وبعدها ارجع فعّلها."
        )
        accessibilityBtn = button("فتح إعدادات إمكانية الوصول") {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "افتح الإعدادات ← إمكانية الوصول ← التطبيقات المثبتة ← إيماءاتي وفعّلها",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        root.addView(accessibilityBtn)

        notificationsStatusView = text("", 16f).apply { setPadding(0, dp(16), 0, 0) }
        root.addView(notificationsStatusView)
        explanation(
            root,
            "حتى يبين إشعار ثابت طول ما وضع التقليب شغال، وبيه زر إيقاف. " +
                "بدونها يشتغل التقليب بس ما يبين الإشعار."
        )
        notificationsBtn = button("منح صلاحية الإشعارات") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATIONS
                )
            } else {
                try {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                } catch (e: Exception) {
                    Toast.makeText(
                        this,
                        "افتح الإعدادات ← التطبيقات ← إيماءاتي ← الإشعارات وفعّلها",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        root.addView(notificationsBtn)
    }

    private fun addTrialSection(root: LinearLayout) {
        sectionTitle(root, "وضع التجربة")
        explanation(
            root,
            "جرّب إشارتك هنا أولاً: تشوف الكاميرا وشنو دا ينكشف، بدون تقليب فعلي. " +
                "بالنمط المختار بالإعدادات: أشر بسبابتك وثبّت لحظة، أو مدّ إبهامك " +
                "من قبضة بالاتجاه وثبّته، أو سوِّ قبضة وافتحها بنفضة بالاتجاه، " +
                "أو حرّك كفك المفتوح. خلي الهاتف ثابت وكدامك."
        )
        trialBtn = button("تشغيل التجربة") {
            if (trialOn) stopTrial() else startTrial()
        }
        root.addView(trialBtn)

        val container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)
            ).apply { topMargin = dp(10) }
            visibility = View.GONE
        }
        val preview = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        container.addView(preview)
        previewView = preview
        trialContainer = container
        root.addView(container)

        trialStatusView = text("", 17f, bold = true).apply {
            setTextColor(ACCENT)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        root.addView(trialStatusView)
    }

    private fun addRunSection(root: LinearLayout) {
        sectionTitle(root, "وضع التقليب")
        explanation(
            root,
            "من تشغّله، روح لأي تطبيق وقلّب بإشارتك. الكاميرا تظل شغالة طول ما هو مفعّل، " +
                "فهي تصرف بطارية وتحمّي الهاتف شوية؛ أوقفه من تخلص. ما يشتغل وحده أبداً."
        )
        runStatusView = text("", 16f).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(runStatusView)
        runBtn = button("تشغيل وضع التقليب") { toggleFlipMode() }
        root.addView(runBtn)
    }

    /** Group: gesture mode choice, reverse direction, hold time. */
    private fun addModeGroup(root: LinearLayout) {
        root.addView(text("اختيار النمط", 17f).apply { setPadding(0, dp(16), 0, 0) })
        val flickRadio = RadioButton(this).apply {
            text = "✊🖐️ نفضة الكف (قبضة تنفتح)"
            textSize = 17f
        }
        val palmRadio = RadioButton(this).apply {
            text = "✋ تحريك الكف"
            textSize = 17f
        }
        val pointRadio = RadioButton(this).apply {
            text = "☝️ تأشير بالسبابة"
            textSize = 17f
        }
        val thumbRadio = RadioButton(this).apply {
            text = "👍 إيماء بالإبهام"
            textSize = 17f
        }
        val modeGroup = RadioGroup(this).apply {
            addView(pointRadio)
            addView(thumbRadio)
            addView(flickRadio)
            addView(palmRadio)
            check(
                when (Prefs.gestureMode(this@MainActivity)) {
                    Prefs.GestureMode.POINT -> pointRadio.id
                    Prefs.GestureMode.PALM -> palmRadio.id
                    Prefs.GestureMode.FLICK -> flickRadio.id
                    Prefs.GestureMode.THUMB -> thumbRadio.id
                }
            )
            setOnCheckedChangeListener { _, checkedId ->
                Prefs.setGestureMode(
                    this@MainActivity,
                    when (checkedId) {
                        pointRadio.id -> Prefs.GestureMode.POINT
                        palmRadio.id -> Prefs.GestureMode.PALM
                        thumbRadio.id -> Prefs.GestureMode.THUMB
                        else -> Prefs.GestureMode.FLICK
                    }
                )
                trialGate.reset()
                trialPalmDetector.reset()
                trialFlickDetector.reset()
                updateInstructions()
            }
        }
        root.addView(modeGroup)
        explanation(
            root,
            "تأشير بالسبابة (الافتراضي): سبابة ممدودة وبقية الأصابع مطوية وثبات لحظة. " +
                "إيماء بالإبهام: قبضة وإبهامك ممدود بالاتجاه وبقية أصابعك مطوية وثبات لحظة. " +
                "نفضة الكف: قبضة مسدودة تنفتح بنفضة بالاتجاه، وبعد كل مرة ارجع قبضة. " +
                "تحريك الكف: افتح كفك وحرّك إيدك كلها بالاتجاه."
        )

        val reverseSwitch = Switch(this).apply {
            text = "عكس الاتجاه"
            textSize = 17f
            isChecked = Prefs.reverseDirection(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnCheckedChangeListener { _, checked ->
                Prefs.setReverseDirection(this@MainActivity, checked)
            }
        }
        root.addView(reverseSwitch)
        explanation(
            root,
            "مطفّي: اتجاه إشارتك هو اتجاه السحبة. مشغّل: تنعكس الاتجاهات الأربعة كلها، ليفوك يرجع للسابق ويمين يصير سحبة يسار."
        )

        holdValueView = text("", 17f).apply { setPadding(0, dp(16), 0, 0) }
        root.addView(holdValueView)
        val steps = (Prefs.HOLD_MAX_MS - Prefs.HOLD_MIN_MS) / Prefs.HOLD_STEP_MS
        val holdSeek = SeekBar(this).apply {
            max = steps
            progress = ((Prefs.holdMs(this@MainActivity).toInt() - Prefs.HOLD_MIN_MS) /
                Prefs.HOLD_STEP_MS).coerceIn(0, steps)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = Prefs.HOLD_MIN_MS + progress * Prefs.HOLD_STEP_MS
                    Prefs.setHoldMs(this@MainActivity, value)
                    updateHoldLabel()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(holdSeek)
        explanation(
            root,
            "بنمطي التأشير والإبهام: شكد لازم تثبّت إشارتك قبل ما تقلّب. زوّدها إذا صارت تقليبات بالغلط، " +
                "وقلّلها إذا حسيت الاستجابة بطيئة. الافتراضي 350 ملي ثانية."
        )
        updateHoldLabel()

    }

    /** Group: flip feedback. */
    private fun addFlipGroup(root: LinearLayout) {
        val vibrateSwitch = Switch(this).apply {
            text = "اهتزاز عند التقليب"
            textSize = 17f
            isChecked = Prefs.vibrateOnFlip(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
            setOnCheckedChangeListener { _, checked ->
                Prefs.setVibrateOnFlip(this@MainActivity, checked)
            }
        }
        root.addView(vibrateSwitch)
        explanation(root, "هزة خفيفة من تنفذ التقليبة، حتى تحس أنها اشتغلت وانت بغير تطبيق.")

    }

    /** Tile shortcut, inside the permissions group. */
    private fun addTileSection(root: LinearLayout) {
        root.addView(text("بلاطة الستارة", 17f).apply { setPadding(0, dp(16), 0, 0) })
        explanation(
            root,
            "بلاطة «إيماءاتي» بالستارة تشغّل التقليب وتوقفه بضغطة. أندرويد ما " +
                "يضيفها وحده: اضغط الزر جوّه واقبل الإضافة، أو يدوياً اسحب " +
                "الستارة مرتين، اضغط تعديل (القلم)، واسحب بلاطة إيماءاتي لمكانها. " +
                "ضغطة التشغيل تفتح التطبيق لحظة ويشتغل وحده، لأن أندرويد يمنع " +
                "تشغيل الكاميرا من الستارة مباشرة، وضغطة الإيقاف توقفه بدون فتح."
        )
        root.addView(button("إضافة بلاطة إيماءاتي للستارة") { requestAddTile() })
    }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(
                this,
                "اسحب الستارة مرتين، اضغط تعديل، واسحب بلاطة إيماءاتي لمكانها",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val manager = getSystemService(StatusBarManager::class.java)
        manager?.requestAddTileService(
            ComponentName(this, GestureTileService::class.java),
            "إيماءاتي",
            Icon.createWithResource(this, R.drawable.ic_stat_gesture),
            { runnable -> runOnUiThread(runnable) }
        ) { result ->
            Toast.makeText(
                this,
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                    "انضافت البلاطة للستارة ✓"
                } else {
                    "ما انضافت. جرّب يدوياً: الستارة مرتين، تعديل، اسحب بلاطة إيماءاتي"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun updateHoldLabel() {
        holdValueView?.text = "مدة ثبات الإشارة: ${Prefs.holdMs(this)} ملي ثانية"
    }

    // ---------- permission status ----------

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = getSystemService(NotificationManager::class.java)
        return manager?.areNotificationsEnabled() ?: true
    }

    private fun refreshStatuses() {
        val camera = hasCameraPermission()
        cameraStatusView?.text = if (camera) "الكاميرا: ممنوحة ✓" else "الكاميرا: ما ممنوحة ✗"
        cameraBtn?.visibility = if (camera) View.GONE else View.VISIBLE

        val accessibility = SwipeAccessibilityService.isEnabled(this)
        accessibilityStatusView?.text =
            if (accessibility) "إمكانية الوصول: مفعّلة ✓" else "إمكانية الوصول: ما مفعّلة ✗"
        accessibilityBtn?.visibility = if (accessibility) View.GONE else View.VISIBLE

        val notifications = hasNotificationPermission()
        notificationsStatusView?.text =
            if (notifications) "الإشعارات: ممنوحة ✓" else "الإشعارات: ما ممنوحة ✗"
        notificationsBtn?.visibility = if (notifications) View.GONE else View.VISIBLE

        val running = GestureService.isRunning
        runStatusView?.text = if (running) {
            "وضع التقليب شغال هسه ✓ روح لأي تطبيق وقلّب بإشارتك، أو أوقفه من الإشعار."
        } else {
            "وضع التقليب واقف."
        }
        runBtn?.text = if (running) "إيقاف وضع التقليب" else "تشغيل وضع التقليب"
        trialBtn?.text = if (trialOn) "إيقاف التجربة" else "تشغيل التجربة"
    }

    // ---------- trial mode ----------

    private fun startTrial() {
        if (GestureService.isRunning) {
            Toast.makeText(
                this,
                "أوقف وضع التقليب أولاً، الكاميرا ما تشتغل بمكانين بنفس الوقت",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!hasCameraPermission()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            Toast.makeText(this, "امنح صلاحية الكاميرا أولاً", Toast.LENGTH_LONG).show()
            return
        }
        val analyzer = HandAnalyzer(
            context = this,
            onFrame = { frame -> onTrialFrame(frame) },
            onError = { message ->
                runOnUiThread {
                    Toast.makeText(this, "التجربة وقفت: $message", Toast.LENGTH_LONG).show()
                    stopTrial()
                }
            }
        )
        trialAnalyzer = analyzer
        if (!analyzer.isReady) {
            trialAnalyzer = null
            analyzer.close()
            return
        }
        trialOn = true
        trialGate.reset()
        trialPalmDetector.reset()
        trialFlickDetector.reset()
        trialContainer?.visibility = View.VISIBLE
        trialStatusView?.apply {
            visibility = View.VISIBLE
            text = when (Prefs.gestureMode(this@MainActivity)) {
                Prefs.GestureMode.THUMB ->
                    "ما شايف إبهام… سوِّ قبضة ومدّ إبهامك بس وبقية أصابعك مطوية"
                Prefs.GestureMode.FLICK ->
                    "ما شايف إيد… ارفع قبضتك ✊ كدام الكاميرا"
                Prefs.GestureMode.PALM ->
                    "ما شايف إيد… ارفع كفك المفتوح كدام الكاميرا"
                Prefs.GestureMode.POINT ->
                    "ما شايف إشارة… أشر بسبابتك بس وبقية أصابعك مطوية"
            }
        }
        refreshStatuses()

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            // Trial stopped while the provider was loading: do not bind.
            if (!trialOn) return@addListener
            try {
                val provider = future.get()
                trialProvider = provider
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView?.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(analyzer.executor, analyzer.analyzer())
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    analysis
                )
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "ما كدرت أفتح الكاميرا الأمامية: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
                stopTrial()
            }
        }, { runnable -> Handler(Looper.getMainLooper()).post(runnable) })
    }

    private fun stopTrial() {
        trialOn = false
        try {
            trialProvider?.unbindAll()
        } catch (_: Exception) {
            // Camera already released.
        }
        trialProvider = null
        trialAnalyzer?.close()
        trialAnalyzer = null
        trialGate.reset()
        trialPalmDetector.reset()
        trialFlickDetector.reset()
        trialContainer?.visibility = View.GONE
        trialStatusView?.visibility = View.GONE
        refreshStatuses()
    }

    /** Instructions at the top follow the chosen gesture mode. */
    private fun updateInstructions() {
        instructionsView?.text = when (Prefs.gestureMode(this)) {
            Prefs.GestureMode.FLICK ->
                "✊ سوِّ قبضة كدام الكاميرا، بعدين افتح كفك بنفضة بالاتجاه:\n" +
                    "تنفتح ليفوك للتالي، تنفتح ليجوه للسابق، وتنفتح يمين ويسار لسحبة بنفس الاتجاه.\n" +
                    "الكف ما يحتاج يبقى مفتوحاً: بعد كل مرة ارجع قبضة، وافتحها من جديد للتقليبة الجاية."
            Prefs.GestureMode.PALM ->
                "✋ افتح كفك كدام الكاميرا وحرّك إيدك كلها:\n" +
                    "ليفوك للتالي، ليجوه للسابق، يمين لسحبة يمين، يسار لسحبة يسار.\n" +
                    "حركة وحدة واضحة، وبعدها وقّف إيدك لحظة أو نزّلها قبل التقليبة الجاية."
            Prefs.GestureMode.POINT ->
                "☝️ للتالي: سبابتك ممدودة ليفوك وبقية أصابعك مطوية، وثبّتها لحظة.\n" +
                    "👇 للسابق: اقلب إيدك وسبابتك ممدودة ليجوه وبقية أصابعك مطوية، وثبّتها لحظة.\n" +
                    "👉 سحبة يمين و👈 سحبة يسار: دوّر معصمك وسبابتك ممدودة ليمينك أو يسارك وبقية أصابعك مطوية، وثبّتها لحظة.\n" +
                    "الاتجاه المعاكس يشتغل مباشرة بعد تقليبة، وتكرار نفس الاتجاه يحتاج تطوي سبابتك لحظة وترجع تأشّر."
            Prefs.GestureMode.THUMB ->
                "👍 للتالي: سوِّ قبضة ومدّ إبهامك ليفوك وبقية أصابعك مطوية، وثبّته لحظة.\n" +
                    "👎 للسابق: اقلب إيدك وإبهامك ممدود ليجوه وبقية أصابعك مطوية، وثبّته لحظة.\n" +
                    "سحبة يمين ويسار: دوّر معصمك وإبهامك ممدود ليمينك أو يسارك وبقية أصابعك مطوية، وثبّته لحظة.\n" +
                    "الاتجاه المعاكس يشتغل مباشرة بعد تقليبة بدون ما تنزّل إيدك، وتكرار نفس الاتجاه يحتاج تطوي إبهامك لحظة وترجع تمدّه."
        }
    }

    private fun onTrialFrame(frame: HandFrame) {
        val now = SystemClock.uptimeMillis()
        val mode = Prefs.gestureMode(this)
        val fired = when (mode) {
            Prefs.GestureMode.FLICK -> trialFlickDetector.onFrame(frame.palm, now)
            Prefs.GestureMode.PALM -> trialPalmDetector.onFrame(frame.palm, now)
            Prefs.GestureMode.POINT ->
                trialGate.onFrame(frame.pointing, now, Prefs.holdMs(this))
            Prefs.GestureMode.THUMB ->
                trialGate.onFrame(frame.thumb, now, Prefs.holdMs(this))
        }
        runOnUiThread {
            if (!trialOn) return@runOnUiThread
            when {
                fired == Direction.UP -> {
                    trialFiredUntil = now + 1500L
                    trialStatusView?.text = when (mode) {
                        Prefs.GestureMode.FLICK -> "انفتحت ليفوك ✓ — هنا راح يقلّب للالتالي"
                        Prefs.GestureMode.THUMB -> "إبهام ليفوك ✓ — هنا راح يقلّب للالتالي"
                        else -> "ليفوك ✓ — هنا راح يقلّب للالتالي"
                    }
                }
                fired == Direction.DOWN -> {
                    trialFiredUntil = now + 1500L
                    trialStatusView?.text = when (mode) {
                        Prefs.GestureMode.FLICK -> "انفتحت ليجوه ✓ — هنا راح يرجع للسابق"
                        Prefs.GestureMode.THUMB -> "إبهام ليجوه ✓ — هنا راح يرجع للسابق"
                        else -> "ليجوه ✓ — هنا راح يرجع للسابق"
                    }
                }
                fired == Direction.RIGHT -> {
                    trialFiredUntil = now + 1500L
                    trialStatusView?.text = when (mode) {
                        Prefs.GestureMode.FLICK -> "انفتحت يمين ✓ — هنا راح يسحب يمين"
                        Prefs.GestureMode.THUMB -> "إبهام يمين ✓ — هنا راح يسحب يمين"
                        else -> "يمين ✓ — هنا راح يسحب يمين"
                    }
                }
                fired == Direction.LEFT -> {
                    trialFiredUntil = now + 1500L
                    trialStatusView?.text = when (mode) {
                        Prefs.GestureMode.FLICK -> "انفتحت يسار ✓ — هنا راح يسحب يسار"
                        Prefs.GestureMode.THUMB -> "إبهام يسار ✓ — هنا راح يسحب يسار"
                        else -> "يسار ✓ — هنا راح يسحب يسار"
                    }
                }
                now >= trialFiredUntil -> {
                    trialStatusView?.text = when (mode) {
                        Prefs.GestureMode.FLICK -> when (trialFlickDetector.seen) {
                            FistFlickDetector.Seen.FIST ->
                                "شايف قبضة ✊ هسه افتحها بنفضة ليفوك أو ليجوه أو يمين أو يسار"
                            FistFlickDetector.Seen.OPEN ->
                                "كفك مفتوح 🖐️ ارجع قبضة حتى تجهز للتقليبة الجاية"
                            FistFlickDetector.Seen.OTHER ->
                                "شايف إيدك… سوِّ قبضة مسدودة ✊ أولاً"
                            FistFlickDetector.Seen.NO_HAND ->
                                "ما شايف إيد… ارفع قبضتك ✊ كدام الكاميرا"
                        }
                        Prefs.GestureMode.PALM -> when {
                            frame.palm?.open == true ->
                                "شايف كفك ✋ حرّكه ليفوك أو ليجوه أو يمين أو يسار"
                            frame.palm != null ->
                                "شايف إيدك بس الكف مو مفتوح… افتح أصابعك"
                            else -> "ما شايف إيد… ارفع كفك المفتوح كدام الكاميرا"
                        }
                        Prefs.GestureMode.POINT -> when (frame.pointing) {
                            Direction.UP -> "إشارة ليفوك ✓"
                            Direction.DOWN -> "إشارة ليجوه ✓"
                            Direction.RIGHT -> "إشارة يمين ✓"
                            Direction.LEFT -> "إشارة يسار ✓"
                            null ->
                                "ما شايف إشارة… أشر بسبابتك بس وبقية أصابعك مطوية"
                        }
                        Prefs.GestureMode.THUMB -> when (frame.thumb) {
                            Direction.UP -> "إبهام ليفوك ✓"
                            Direction.DOWN -> "إبهام ليجوه ✓"
                            Direction.RIGHT -> "إبهام يمين ✓"
                            Direction.LEFT -> "إبهام يسار ✓"
                            null ->
                                "ما شايف إبهام… سوِّ قبضة ومدّ إبهامك بس وبقية أصابعك مطوية"
                        }
                    }
                }
            }
        }
    }

    // ---------- flip mode ----------

    private fun toggleFlipMode() {
        if (GestureService.isRunning) {
            GestureService.stop(this)
            refreshStatuses()
            return
        }
        if (!hasCameraPermission()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            Toast.makeText(this, "امنح صلاحية الكاميرا أولاً", Toast.LENGTH_LONG).show()
            return
        }
        if (!SwipeAccessibilityService.isEnabled(this)) {
            Toast.makeText(
                this,
                "فعّل خدمة إمكانية الوصول أولاً، بدونها ما يكدر يقلّب بغير تطبيقات",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!hasNotificationPermission()) {
            Toast.makeText(
                this,
                "تنبيه: بدون صلاحية الإشعارات ما يبين إشعار الإيقاف، بس التقليب يشتغل",
                Toast.LENGTH_LONG
            ).show()
        }
        // The service takes the camera; the trial must let go first.
        if (trialOn) stopTrial()
        GestureService.start(this)
        Toast.makeText(
            this,
            "اشتغل وضع التقليب ✓ روح لأي تطبيق وقلّب بإشارتك",
            Toast.LENGTH_LONG
        ).show()
        refreshStatuses()
    }

    // ---------- in-app updates ----------
    // Checks GitHub releases for Ahmadeyad4/gestures and downloads the
    // new Imaati.apk inside the app, with real pause/resume: the
    // partial file stays in filesDir and resume sends a Range
    // request continuing from the saved byte count. Internet is used
    // only for this; camera frames never leave the device. The
    // serial number (versionCode) grows with every release and the
    // signing key is fixed, so the update installs over the old
    // version, no uninstall, and settings stay.

    private fun installedVersionCode(): Long = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    private fun installedVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun updateDir(): File = File(filesDir, "updates").apply { mkdirs() }

    private fun partialFile(number: Long): File =
        File(updateDir(), "Imaati-v$number.apk.part")

    private fun completeFile(number: Long): File =
        File(updateDir(), "Imaati-v$number.apk")

    private fun updatePrefs() = getSharedPreferences("imaati_updates", Context.MODE_PRIVATE)

    private fun addUpdateSection(root: LinearLayout) {
        root.addView(text(
            "الرقم التسلسلي الحالي: v${installedVersionName()} " +
                "(تسلسلي ${installedVersionCode()})",
            15f
        ).apply { setPadding(0, dp(16), 0, 0) })
        explanation(
            root,
            "الإنترنت يُستخدم بس لفحص وتنزيل التحديثات من GitHub، " +
                "وتصوير الكاميرا ما يغادر هذا الهاتف أبداً. التحديث يثبت فوق " +
                "النسخة الحالية بدون حذف وإعداداتك تبقى."
        )
        val autoSwitch = Switch(this).apply {
            text = "التحديث التلقائي"
            textSize = 17f
            isChecked = Prefs.autoUpdate(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            setOnCheckedChangeListener { _, checked ->
                Prefs.setAutoUpdate(this@MainActivity, checked)
                if (checked) {
                    // Just switched on: check now, don't wait for the
                    // next open.
                    maybeAutoUpdate(force = true)
                } else if (downloading && downloadStartedByAuto) {
                    // Turning it off stops the automatic download it
                    // started (the partial stays saved). A download
                    // the user started by hand keeps going.
                    pauseDownload(userPaused = false)
                }
            }
        }
        root.addView(autoSwitch)
        explanation(
            root,
            "من تفتح التطبيق يفحص وينزّل التحديث وحده ويفتح شاشة التثبيت، " +
                "وانت تضغط تأكيد التثبيت بشاشة النظام. إطفاؤه يوقف التلقائي بس، " +
                "والأزرار اليدوية جوّه تبقى شغالة."
        )
        val status = text("", 15f).apply {
            setTextColor(ACCENT)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        updateStatusView = status
        root.addView(status)
        val progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        updateProgressView = progress
        root.addView(progress)
        checkUpdateBtn = button("التحقق من التحديثات") { checkForUpdate() }
        root.addView(checkUpdateBtn)
        downloadUpdateBtn = button("تنزيل التحديث") { startDownload() }
        root.addView(downloadUpdateBtn)
        pauseUpdateBtn = button("إيقاف مؤقت") { pauseDownload(userPaused = true) }
        root.addView(pauseUpdateBtn)
        installUpdateBtn = button("تثبيت التحديث") { installDownloadedUpdate() }
        root.addView(installUpdateBtn)
        restoreSavedUpdate()
        refreshUpdateButtons()
        if (pendingAutostart) {
            pendingAutostart = false
            // Tile tap on Android 14+: start flip mode by itself, no
            // second tap. If a permission is missing, open the
            // permissions group, which is what the user needs.
            if (!GestureService.isRunning && hasCameraPermission() &&
                SwipeAccessibilityService.isEnabled(this)
            ) {
                toggleFlipMode()
            } else if (!GestureService.isRunning) {
                showScreen(Screen.PERMISSIONS)
            }
        }
    }

    /** After reopening the app, surface a saved partial/complete download. */
    private fun restoreSavedUpdate() {
        if (latestTag != null) return
        val prefs = updatePrefs()
        val number = prefs.getLong("number", 0L)
        if (number <= installedVersionCode()) return
        val tag = prefs.getString("tag", null) ?: return
        val url = prefs.getString("url", null) ?: return
        latestTag = tag
        latestNumber = number
        latestApkUrl = url
        latestApkSize = prefs.getLong("size", -1L)
        val complete = completeFile(number)
        val partial = partialFile(number)
        when {
            complete.exists() && complete.length() > 0 ->
                setUpdateStatus("التحديث $tag منزّل وجاهز. اضغط «تثبيت التحديث».")
            partial.exists() && partial.length() > 0 ->
                setUpdateStatus(
                    "عندك تنزيل موقّف للتحديث $tag (${percentOf(partial.length())}٪). " +
                        "اضغط «استمرار التنزيل» ويكمل من حيث وقف."
                )
            else ->
                setUpdateStatus("اكو تحديث جديد: $tag (رقمك التسلسلي الحالي ${installedVersionCode()})")
        }
    }

    /**
     * Automatic update, once per app open when the switch is on:
     * check (throttled, so reopening/rotating never spams GitHub),
     * download a newer release by itself, and open the installer when
     * it lands. A download the user paused by hand in this open is
     * never resumed automatically. [force] is the switch just turned
     * on by hand: check now regardless of the throttle.
     */
    private fun maybeAutoUpdate(force: Boolean = false) {
        if (!Prefs.autoUpdate(this)) return
        if (autoHandledThisOpen && !force) return
        autoHandledThisOpen = true
        if (checkingUpdate || downloading) return
        val number = latestNumber
        if (number > installedVersionCode() && latestApkUrl != null) {
            val complete = completeFile(number)
            if (complete.exists() && complete.length() > 0) {
                maybeAutoOpenInstaller()
                return
            }
        }
        val now = System.currentTimeMillis()
        val lastCheck = updatePrefs().getLong("last_auto_check", 0L)
        if (force || now - lastCheck >= AUTO_CHECK_MIN_INTERVAL_MS) {
            updatePrefs().edit().putLong("last_auto_check", now).apply()
            checkForUpdate(auto = true)
        } else if (number > installedVersionCode() && latestApkUrl != null &&
            number != autoPausedNumber &&
            partialFile(number).let { it.exists() && it.length() > 0 }
        ) {
            // Checked recently and a partial download is waiting:
            // resume it instead of checking again.
            startDownload(auto = true)
        }
    }

    /**
     * Open the system installer over the current version, once per
     * release: if the user cancels the install, reopening the app
     * shows the ready status and button instead of popping the
     * installer again. Without the install permission it never opens
     * settings by itself; the install button walks through that.
     */
    private fun maybeAutoOpenInstaller() {
        if (!Prefs.autoUpdate(this) || !isForeground) return
        val number = latestNumber
        if (number <= installedVersionCode()) return
        val complete = completeFile(number)
        if (!complete.exists() || complete.length() == 0L) return
        if (updatePrefs().getLong("auto_install_prompted", 0L) == number) {
            setUpdateStatus(
                "التحديث ${latestTag ?: ""} منزّل وجاهز. اضغط «تثبيت التحديث» " +
                    "ويثبت فوق النسخة الحالية بدون حذف."
            )
            refreshUpdateButtons()
            return
        }
        if (!canInstallPackages()) {
            setUpdateStatus(
                "التحديث ${latestTag ?: ""} نزل كاملاً ✓ بس إذن التثبيت ما ممنوح بعد. " +
                    "اضغط «تثبيت التحديث» واسمح لإيماءاتي من الشاشة اللي تفتح."
            )
            refreshUpdateButtons()
            return
        }
        updatePrefs().edit().putLong("auto_install_prompted", number).apply()
        setUpdateStatus(
            "نزل التحديث ${latestTag ?: ""} كاملاً ✓ دا أفتح التثبيت، " +
                "اضغط تأكيد التثبيت ويثبت فوق النسخة الحالية بدون حذف."
        )
        refreshUpdateButtons()
        openInstaller()
    }

    private fun percentOf(done: Long): Int =
        if (latestApkSize > 0) (done * 100 / latestApkSize).toInt().coerceIn(0, 100) else 0

    private fun setUpdateStatus(s: String) {
        updateStatusView?.apply {
            text = s
            visibility = View.VISIBLE
        }
    }

    private fun refreshUpdateButtons() {
        val number = latestNumber
        val hasUpdate = latestApkUrl != null && number > installedVersionCode()
        val complete = hasUpdate && completeFile(number).let { it.exists() && it.length() > 0 }
        val partialBytes = if (hasUpdate) partialFile(number).length() else 0L
        checkUpdateBtn?.isEnabled = !checkingUpdate && !downloading
        downloadUpdateBtn?.apply {
            visibility = if (hasUpdate && !complete && !downloading) View.VISIBLE else View.GONE
            text = if (partialBytes > 0) "استمرار التنزيل" else "تنزيل التحديث"
        }
        pauseUpdateBtn?.visibility = if (downloading) View.VISIBLE else View.GONE
        installUpdateBtn?.visibility = if (complete && !downloading) View.VISIBLE else View.GONE
        updateProgressView?.apply {
            when {
                downloading -> {
                    visibility = View.VISIBLE
                    progress = percentOf(partialBytes)
                }
                hasUpdate && !complete && partialBytes > 0 -> {
                    visibility = View.VISIBLE
                    progress = percentOf(partialBytes)
                }
                else -> visibility = View.GONE
            }
        }
    }

    private fun checkForUpdate(auto: Boolean = false) {
        if (checkingUpdate || downloading) return
        checkingUpdate = true
        refreshUpdateButtons()
        setUpdateStatus(
            if (auto) "فحص تلقائي عن تحديث جديد…" else "دا أفحص أكو تحديث جديد…"
        )
        Thread {
            try {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Imaati")
                }
                if (conn.responseCode != 200) throw Exception("HTTP " + conn.responseCode)
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val release = JSONObject(json)
                val tag = release.optString("tag_name")
                var apkUrl: String? = null
                var apkSize = -1L
                val assets = release.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name") == "Imaati.apk") {
                            apkUrl = asset.optString("browser_download_url")
                            apkSize = asset.optLong("size", -1L)
                            break
                        }
                    }
                }
                val number = tag.filter { it.isDigit() }.toLongOrNull() ?: 0L
                val current = installedVersionCode()
                runOnUiThread {
                    checkingUpdate = false
                    when {
                        apkUrl == null ->
                            setUpdateStatus("ما لكيت ملف التثبيت بالإصدار الأخير، جرّب بعد شوية.")
                        number > current -> {
                            if (number != latestNumber) {
                                // A different release than any saved partial:
                                // old partials are useless, drop them.
                                updateDir().listFiles()?.forEach { f ->
                                    if (f.name != partialFile(number).name &&
                                        f.name != completeFile(number).name
                                    ) f.delete()
                                }
                            }
                            latestTag = tag
                            latestNumber = number
                            latestApkUrl = apkUrl
                            latestApkSize = apkSize
                            updatePrefs().edit()
                                .putString("tag", tag)
                                .putLong("number", number)
                                .putString("url", apkUrl)
                                .putLong("size", apkSize)
                                .apply()
                            val complete = completeFile(number)
                            val partial = partialFile(number)
                            // Automatic path: download it by itself,
                            // unless the switch was turned off while
                            // checking or the user paused this release
                            // by hand in this open.
                            val autoGo = auto && Prefs.autoUpdate(this@MainActivity) &&
                                number != autoPausedNumber
                            when {
                                complete.exists() && complete.length() > 0 -> {
                                    if (autoGo) maybeAutoOpenInstaller()
                                    else setUpdateStatus(
                                        "التحديث $tag منزّل وجاهز. اضغط «تثبيت التحديث»."
                                    )
                                }
                                autoGo -> startDownload(auto = true)
                                partial.exists() && partial.length() > 0 ->
                                    setUpdateStatus(
                                        "اكو تحديث جديد: $tag، وعندك جزء منزّل منه " +
                                            "(${percentOf(partial.length())}٪). اضغط «استمرار التنزيل»."
                                    )
                                else ->
                                    setUpdateStatus(
                                        "اكو تحديث جديد: $tag (رقمك التسلسلي الحالي $current). " +
                                            "اضغط «تنزيل التحديث»."
                                    )
                            }
                        }
                        else -> {
                            latestTag = null
                            latestNumber = 0L
                            latestApkUrl = null
                            setUpdateStatus("أنت على أحدث إصدار ✓ (الرقم التسلسلي $current)")
                        }
                    }
                    refreshUpdateButtons()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    checkingUpdate = false
                    // Automatic check failing stays a quiet status in
                    // this section, never a popup on every open.
                    setUpdateStatus(
                        if (auto)
                            "الفحص التلقائي ما كدر يوصل للنت هالمرة. " +
                                "تكدر تفحص يدوياً من الزر جوّه متى ما تريد."
                        else
                            "ما كدرت أفحص التحديث. تأكد أكو إنترنت وجرّب مرة ثانية."
                    )
                    refreshUpdateButtons()
                }
            }
        }.start()
    }

    private fun startDownload(auto: Boolean = false) {
        val url = latestApkUrl ?: return
        val number = latestNumber
        if (downloading || number <= 0L) return
        // Shared across activity instances: rotating mid-download
        // must not start a second writer on the same partial file.
        if (activeDownloadNumber != 0L) return
        activeDownloadNumber = number
        downloading = true
        downloadStartedByAuto = auto
        pauseRequested = false
        refreshUpdateButtons()
        Thread {
            val partial = partialFile(number)
            var done = if (partial.exists()) partial.length() else 0L
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Imaati")
                    if (done > 0) setRequestProperty("Range", "bytes=$done-")
                }
                downloadConn = conn
                val code = conn.responseCode
                when {
                    code == 206 -> Unit // resuming from the saved byte count
                    code == 200 -> done = 0L // server ignored Range: start over
                    code == 416 && latestApkSize > 0 && done >= latestApkSize -> {
                        finishDownload(number)
                        return@Thread
                    }
                    else -> throw Exception("HTTP $code")
                }
                val total = when {
                    latestApkSize > 0 -> latestApkSize
                    code == 206 && conn.contentLengthLong > 0 -> done + conn.contentLengthLong
                    else -> conn.contentLengthLong
                }
                if (total > 0) latestApkSize = total
                runOnUiThread {
                    setUpdateStatus(
                        "دا أنزّل التحديث ${latestTag ?: ""}… ${percentOf(done)}٪"
                    )
                    refreshUpdateButtons()
                }
                conn.inputStream.use { input ->
                    FileOutputStream(partial, done > 0).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (pauseRequested) {
                                output.flush()
                                runOnUiThread {
                                    downloading = false
                                    activeDownloadNumber = 0L
                                    setUpdateStatus(
                                        "توقف التنزيل مؤقتاً عند ${percentOf(done)}٪. " +
                                            "الجزء المنزّل محفوظ، واضغط «استمرار التنزيل» متى ما تريد."
                                    )
                                    refreshUpdateButtons()
                                }
                                return@Thread
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            val snapshot = done
                            runOnUiThread {
                                updateProgressView?.progress = percentOf(snapshot)
                                setUpdateStatus(
                                    "دا أنزّل التحديث ${latestTag ?: ""}… ${percentOf(snapshot)}٪"
                                )
                            }
                        }
                        output.flush()
                    }
                }
                if (total > 0 && done != total) {
                    // Connection dropped mid-download: keep the partial.
                    runOnUiThread {
                        downloading = false
                        activeDownloadNumber = 0L
                        setUpdateStatus(
                            "انقطع التنزيل عند ${percentOf(done)}٪. الجزء المنزّل محفوظ، " +
                                "تأكد من النت واضغط «استمرار التنزيل» ويكمل من حيث وقف."
                        )
                        refreshUpdateButtons()
                    }
                    return@Thread
                }
                finishDownload(number)
            } catch (e: Exception) {
                runOnUiThread {
                    downloading = false
                    activeDownloadNumber = 0L
                    val saved = if (partial.exists()) partial.length() else 0L
                    setUpdateStatus(
                        if (pauseRequested)
                            "توقف التنزيل مؤقتاً عند ${percentOf(saved)}٪. " +
                                "الجزء المنزّل محفوظ، واضغط «استمرار التنزيل» متى ما تريد."
                        else if (saved > 0)
                            "انقطع التنزيل عند ${percentOf(saved)}٪. الجزء المنزّل محفوظ، " +
                                "تأكد من النت واضغط «استمرار التنزيل» ويكمل من حيث وقف."
                        else
                            "ما بدأ التنزيل. تأكد أكو إنترنت وجرّب مرة ثانية."
                    )
                    refreshUpdateButtons()
                }
            }
        }.start()
    }

    private fun finishDownload(number: Long) {
        val partial = partialFile(number)
        val complete = completeFile(number)
        if (complete.exists()) complete.delete()
        if (!partial.renameTo(complete)) {
            partial.copyTo(complete, overwrite = true)
            partial.delete()
        }
        runOnUiThread {
            downloading = false
            activeDownloadNumber = 0L
            setUpdateStatus(
                "نزل التحديث ${latestTag ?: ""} كاملاً ✓ اضغط «تثبيت التحديث»، " +
                    "يثبت فوق النسخة الحالية بدون حذف وإعداداتك تبقى."
            )
            refreshUpdateButtons()
            // Automatic update on and app in the foreground: open the
            // system installer straight away (the user still confirms
            // there). Background or switch off: status + button only.
            maybeAutoOpenInstaller()
        }
    }

    private fun pauseDownload(userPaused: Boolean) {
        if (!downloading) return
        if (userPaused) {
            // Paused by hand: the automatic path must not resume
            // this release again in the same app open.
            autoPausedNumber = latestNumber
        }
        pauseRequested = true
        setUpdateStatus("دا أوقف التنزيل…")
        // Unblock a stalled read so the pause takes effect at once;
        // the partial file keeps every byte already written.
        try {
            downloadConn?.disconnect()
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            packageManager.canRequestPackageInstalls()

    private fun installDownloadedUpdate() {
        if (canInstallPackages()) {
            openInstaller()
            return
        }
        // One-time allowance for this app to install packages: explain,
        // open that exact settings screen, onResume continues.
        pendingInstall = true
        setUpdateStatus(
            "حتى يثبّت التحديث، اسمح لإيماءاتي بتثبيت التطبيقات من الشاشة اللي راح تفتح، وبعدها ارجع هنا."
        )
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            pendingInstall = false
            Toast.makeText(
                this,
                "افتح الإعدادات ← التطبيقات ← إيماءاتي ← تثبيت تطبيقات غير معروفة ← سماح، وبعدها اضغط «تثبيت التحديث» مرة ثانية.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openInstaller() {
        val file = completeFile(latestNumber)
        if (!file.exists() || file.length() == 0L) {
            setUpdateStatus("ملف التحديث ما موجود، اضغط «التحقق من التحديثات» ونزّله من جديد.")
            refreshUpdateButtons()
            return
        }
        try {
            val uri = Uri.parse("content://com.imaati.updateprovider/${file.name}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "ما كدرت أفتح التثبيت: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- small UI helpers ----------

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setPadding(dp(20), dp(24), dp(20), dp(24))
    }

    private fun scroll(content: View): ScrollView = ScrollView(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        addView(content)
    }

    private fun text(s: String, size: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 17f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { onClick() }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Tile tap asks the app to start flip mode by itself. */
        const val EXTRA_AUTOSTART = "com.imaati.extra.AUTOSTART"
        private const val REQUEST_CAMERA = 2001
        private const val REQUEST_NOTIFICATIONS = 2002
        private const val STATE_AUTO_HANDLED = "auto_update_handled"
        // Automatic checks at most this often, however often the app
        // is reopened; the manual check button is never throttled.
        private const val AUTO_CHECK_MIN_INTERVAL_MS = 30L * 60L * 1000L
        // Release number currently downloading, shared across activity
        // instances so rotation cannot start a duplicate download.
        @Volatile private var activeDownloadNumber = 0L
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/Ahmadeyad4/gestures/releases/latest"
        private val ACCENT = Color.rgb(91, 58, 142)
    }
}
