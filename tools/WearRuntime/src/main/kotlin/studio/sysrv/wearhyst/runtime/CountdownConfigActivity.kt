// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst.runtime

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Only the system chooser may launch exported configuration. The tap route is non-exported. */
class CountdownConfigActivity : CountdownActivity() {
    override fun validLaunch(): Boolean {
        if (intent.action != "studio.sysrv.wearhyst.runtime.CONFIGURE_COUNTDOWN") return false
        val caller = callingPackage ?: return false   // only for-result launches
        val trusted = runCatching {
            val info = packageManager.getApplicationInfo(caller, 0)
            info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)
        if (!trusted) return false
        val component = intent.getParcelableExtra(
            ComplicationDataSourceService.EXTRA_CONFIG_DATA_SOURCE_COMPONENT,
            ComponentName::class.java
        )
        if (component != ComponentName(this, CountdownDataSource::class.java)) return false
        // Wire constants are defined by the public protocol, not supplied dynamically by WFF.
        val type = intent.getIntExtra(ComplicationDataSourceService.EXTRA_CONFIG_COMPLICATION_TYPE, -1)
        return type == 3 || type == 5 // SHORT_TEXT / RANGED_VALUE
    }
}

/** Only an immutable PendingIntent constructed by our provider can enter this route. */
class CountdownTapActivity : CountdownActivity() {
    override fun validLaunch(): Boolean = true
}

/** Platform dialogs respect the user's locale, 12/24h setting and watch OEM time picker. */
abstract class CountdownActivity : Activity() {
    protected abstract fun validLaunch(): Boolean
    private var instanceId: Int = -1
    private lateinit var selected: LocalDateTime
    private lateinit var dateButton: Button
    private lateinit var timeButton: Button
    private lateinit var saveButton: Button
    private lateinit var errorView: TextView
    private var saving = false
    private var zone = ZoneId.systemDefault()
    private val store by lazy { CountdownStore(this) }
    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setResult(RESULT_CANCELED)
        instanceId = runCatching {
            intent.getIntExtra(ComplicationDataSourceService.EXTRA_CONFIG_COMPLICATION_ID, -1)
        }.getOrDefault(-1)
        if (instanceId < 0 || !runCatching { validLaunch() }.getOrDefault(false)) {
            finish()
            return
        }
        val now = Instant.now()
        val stored = store.load(instanceId)?.end?.takeIf { it > now }
        selected = state?.getString("selected")?.let {
            runCatching { LocalDateTime.parse(it) }.getOrNull()
        } ?: LocalDateTime.ofInstant(stored ?: now.plusSeconds(3600), zone)
            .withSecond(0).withNano(0)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val horizontal = maxOf(dp(12), (resources.displayMetrics.widthPixels * .14f).toInt())
            val vertical = maxOf(dp(12), (resources.displayMetrics.heightPixels * .10f).toInt())
            setPadding(horizontal, vertical, horizontal, vertical)
        }
        scroll.addView(content, MATCH_PARENT, WRAP_CONTENT)
        fun row(view: android.view.View) {
            content.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        row(TextView(this).apply {
            text = getString(R.string.runtime_countdown); textSize = 18f
            gravity = Gravity.CENTER
        })
        row(TextView(this).apply {
            text = getString(R.string.runtime_instruction); textSize = 12f
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6))
        })
        dateButton = Button(this).apply {
            minHeight = dp(44)
            setOnClickListener {
                DatePickerDialog(this@CountdownActivity, { _, y, m, d ->
                    selected = LocalDateTime.of(y, m + 1, d, selected.hour, selected.minute)
                    updateLabels()
                }, selected.year, selected.monthValue - 1, selected.dayOfMonth).apply {
                    val current = System.currentTimeMillis()
                    datePicker.minDate = current
                    datePicker.maxDate = current + Countdown.MAX_DURATION_SECONDS * 1000
                }.show()
            }
        }
        timeButton = Button(this).apply {
            minHeight = dp(44)
            setOnClickListener {
                TimePickerDialog(this@CountdownActivity, { _, h, m ->
                    selected = selected.withHour(h).withMinute(m)
                    updateLabels()
                }, selected.hour, selected.minute, DateFormat.is24HourFormat(this@CountdownActivity)).show()
            }
        }
        row(dateButton)
        row(timeButton)
        errorView = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(0xffffb4ab.toInt())
            visibility = android.view.View.GONE
        }
        row(errorView)
        saveButton = Button(this).apply {
            minHeight = dp(44)
            text = getString(R.string.runtime_save)
            setOnClickListener { save() }
        }
        row(saveButton)
        row(Button(this).apply {
            minHeight = dp(44)
            text = getString(android.R.string.cancel)
            setOnClickListener { if (!saving) finish() }
        })
        setContentView(scroll)
        updateLabels()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::selected.isInitialized) outState.putString("selected", selected.toString())
        super.onSaveInstanceState(outState)
    }

    private fun updateLabels() {
        val locale = resources.configuration.locales[0]
        dateButton.text = selected.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        val best = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(this)) "Hm" else "hm")
        timeButton.text = selected.format(DateTimeFormatter.ofPattern(best, locale))
        errorView.visibility = android.view.View.GONE
    }

    private fun showError(id: Int) {
        errorView.text = getString(id)
        errorView.visibility = android.view.View.VISIBLE
    }

    private fun save() {
        if (saving) return
        // A zone change while the dialog was open is not silently interpreted as a new absolute event.
        if (ZoneId.systemDefault() != zone) {
            zone = ZoneId.systemDefault()
            showError(R.string.runtime_zone_changed)
            return
        }
        val end = Countdown.resolveLocal(selected, zone)
        if (end == null) {
            showError(R.string.runtime_ambiguous)
            return
        }
        val timer = Countdown.create(Instant.now(), end)
        if (timer == null) {
            showError(R.string.runtime_range_error)
            return
        }
        saving = true
        saveButton.isEnabled = false
        dateButton.isEnabled = false
        timeButton.isEnabled = false
        val app = applicationContext
        val id = instanceId
        Thread {
            val committed = runCatching { store.save(id, timer) }.getOrDefault(false)
            if (committed) {
                // A single event-driven update; no scheduled background work or wake locks.
                val updateRequested = runCatching {
                    ComplicationDataSourceUpdateRequester.create(
                        app, ComponentName(app, CountdownDataSource::class.java)
                    ).requestUpdate(id)
                }
                // Activation after configuration independently requests data; the event-driven
                // request is best-effort for the existing (tap/edit) instance.
                if (updateRequested.isFailure) android.util.Log.w("WearRuntime", "Countdown update request unavailable")
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (committed) {
                    setResult(RESULT_OK)
                    finish()
                } else {
                    saving = false
                    saveButton.isEnabled = true
                    dateButton.isEnabled = true
                    timeButton.isEnabled = true
                    showError(R.string.runtime_store_error)
                }
            }
        }.start()
    }


}
