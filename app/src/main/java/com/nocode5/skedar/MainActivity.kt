package com.nocode5.skedar

import android.Manifest
import android.app.DatePickerDialog
import android.content.ContentValues
import android.os.*
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.*
import java.io.File
import java.util.*

class MainActivity : AppCompatActivity() {
    private var tts: TextToSpeech? = null
    private var selectedYear = Calendar.getInstance().get(Calendar.YEAR)
    private var selectedMonth = Calendar.getInstance().get(Calendar.MONTH)
    private var selectedDay = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
    private val colorOptions = listOf("Pure White (#FFFFFF)" to "#FFFFFF", "Matte Black (#000000)" to "#000000", "Warm Gold (#FFD54F)" to "#FFD54F", "Coral Red (#FF8A65)" to "#FF8A65", "Mint Green (#81C784)" to "#81C784", "Sky Blue (#4FC3F7)" to "#4FC3F7")

    private val requestPermissionsLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        refreshNextEvent(); findViewById<InteractiveCalendarView>(R.id.interactive_calendar).invalidate()
        SkedarWidgetProvider.updateAllWidgets(this); DailyReminderReceiver.scheduleDaily8AM(this)
    }

    private val importFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val count = if (text.trimStart().startsWith("[")) CalendarHelper.importBackupJson(this, text) else CalendarHelper.importIcsContent(this, text)
            refreshNextEvent(); findViewById<InteractiveCalendarView>(R.id.interactive_calendar).invalidate()
            SkedarWidgetProvider.updateAllWidgets(this)
            Toast.makeText(this, "Imported $count new entry(s)!", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("skedar_prefs", MODE_PRIVATE)
        val calView = findViewById<InteractiveCalendarView>(R.id.interactive_calendar)
        val settingsPanel = findViewById<ScrollView>(R.id.settings_panel)

        calView.monthOffset = 0
        prefs.edit().putInt("month_offset", 0).apply()
        calView.onMonthChanged = { off -> prefs.edit().putInt("month_offset", off).apply(); SkedarWidgetProvider.updateAllWidgets(this) }

        calView.onHeaderTapped = {
            val target = Calendar.getInstance().apply { add(Calendar.MONTH, calView.monthOffset) }
            DatePickerDialog(this, { _, y, m, _ ->
                val now = Calendar.getInstance()
                val diff = (y - now.get(Calendar.YEAR)) * 12 + (m - now.get(Calendar.MONTH))
                calView.monthOffset = diff; prefs.edit().putInt("month_offset", diff).apply(); SkedarWidgetProvider.updateAllWidgets(this)
            }, target.get(Calendar.YEAR), target.get(Calendar.MONTH), 1).show()
        }

        calView.onDateTapped = { y, m, d ->
            val holidays = HolidayRepository.getHolidaysForDate(y, m, d)
            val local = CalendarHelper.getLocalEntriesForDate(this, y, m, d)
            val google = CalendarHelper.getGoogleEventsForDate(this, y, m, d)
            val all = (local + google + holidays.map { it.title }).distinct()
            val msg = if (all.isEmpty()) "No events, holidays, or saved entries on $d/${m + 1}/$y." else all.joinToString("\n") { "• $it" }
            val b = AlertDialog.Builder(this).setTitle("$d/${m + 1}/$y").setMessage(msg).setPositiveButton("Close", null)
                .setNeutralButton("Add Entry") { _, _ -> selectedYear = y; selectedMonth = m; selectedDay = d; findViewById<Button>(R.id.btn_pick_date).text = "$d/${m + 1}/$y"; settingsPanel.visibility = View.VISIBLE }
            if (local.isNotEmpty()) b.setNegativeButton("Delete Local") { _, _ ->
                val rem = CalendarHelper.deleteLocalEntriesForDate(this, y, m, d)
                calView.invalidate(); SkedarWidgetProvider.updateAllWidgets(this); refreshNextEvent()
                Toast.makeText(this, "Removed $rem local entry(s)", Toast.LENGTH_SHORT).show()
            }
            b.show()
        }

        findViewById<Button>(R.id.btn_today_snap).setOnClickListener { calView.monthOffset = 0; prefs.edit().putInt("month_offset", 0).apply(); SkedarWidgetProvider.updateAllWidgets(this) }
        findViewById<Button>(R.id.btn_toggle_settings).setOnClickListener { refreshNextEvent(); settingsPanel.visibility = View.VISIBLE }
        findViewById<Button>(R.id.btn_close_settings).setOnClickListener { settingsPanel.visibility = View.GONE; calView.invalidate() }

        findViewById<Button>(R.id.btn_import_ics).setOnClickListener { importFileLauncher.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.btn_clean_duplicates).setOnClickListener { val rem = CalendarHelper.deduplicateEntries(this); refreshNextEvent(); calView.invalidate(); SkedarWidgetProvider.updateAllWidgets(this); Toast.makeText(this, "Removed $rem duplicate entry(s)!", Toast.LENGTH_LONG).show() }
        findViewById<Button>(R.id.btn_inspect_date).setOnClickListener {
            DatePickerDialog(this, { _, y, m, d ->
                val local = CalendarHelper.getLocalEntriesForDate(this, y, m, d)
                val all = (local + HolidayRepository.getHolidaysForDate(y, m, d).map { it.title }).distinct()
                val msg = if (all.isEmpty()) "No entries on $d/${m + 1}/$y." else all.joinToString("\n") { "• $it" }
                val dlg = AlertDialog.Builder(this).setTitle("$d/${m + 1}/$y").setMessage(msg).setPositiveButton("Close", null)
                if (local.isNotEmpty()) {
                    dlg.setNegativeButton("Delete an Item") { _, _ ->
                        val items = local.toTypedArray()
                        AlertDialog.Builder(this).setTitle("Tap item to delete ($d/${m + 1}/$y)")
                            .setItems(items) { _, idx ->
                                CalendarHelper.deleteSingleLocalEntry(this, y, m, d, items[idx])
                                refreshNextEvent(); calView.invalidate(); SkedarWidgetProvider.updateAllWidgets(this)
                                Toast.makeText(this, "Deleted: ${items[idx]}", Toast.LENGTH_SHORT).show()
                            }.setNegativeButton("Cancel", null).show()
                    }
                }
                dlg.show()
            }, selectedYear, selectedMonth, selectedDay).show()
        }
        findViewById<Button>(R.id.btn_export_backup).setOnClickListener {
            try {
                val json = CalendarHelper.exportBackupJson(this)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, "Skedulr_Backup_${System.currentTimeMillis() / 1000}.json")
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                } else {
                    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Skedulr_Backup.json").writeText(json)
                }
                Toast.makeText(this, "Saved backup JSON to Downloads!", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        val rgShapes = findViewById<RadioGroup>(R.id.rg_shapes)
        val sbOpacity = findViewById<SeekBar>(R.id.sb_opacity); val tvAlphaLabel = findViewById<TextView>(R.id.tv_alpha_label)
        val sbScale = findViewById<SeekBar>(R.id.sb_scale); val tvScaleLabel = findViewById<TextView>(R.id.tv_scale_label)
        val cbShowEvents = findViewById<CheckBox>(R.id.cb_show_events); val cbShowHolidays = findViewById<CheckBox>(R.id.cb_show_holidays)
        val cbDailyReminder = findViewById<CheckBox>(R.id.cb_daily_reminder); val spTextColor = findViewById<Spinner>(R.id.sp_text_color)
        val etEntryTitle = findViewById<EditText>(R.id.et_entry_title); val spCategory = findViewById<Spinner>(R.id.sp_category); val btnPickDate = findViewById<Button>(R.id.btn_pick_date)

        val categories = listOf("Event", "Birthday", "Anniversary", "Chore")
        spCategory.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, categories)
        spTextColor.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, colorOptions.map { it.first })
        spTextColor.setSelection(colorOptions.indexOfFirst { it.second == prefs.getString("text_color", "#FFFFFF") }.coerceAtLeast(0))

        btnPickDate.text = "$selectedDay/${selectedMonth + 1}/$selectedYear"
        btnPickDate.setOnClickListener { DatePickerDialog(this, { _, y, m, d -> selectedYear = y; selectedMonth = m; selectedDay = d; btnPickDate.text = "$d/${m + 1}/$y" }, selectedYear, selectedMonth, selectedDay).show() }

        findViewById<Button>(R.id.btn_save_entry).setOnClickListener {
            val title = etEntryTitle.text.toString().trim()
            if (title.isEmpty()) { Toast.makeText(this, "Enter a title first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            val cat = categories[spCategory.selectedItemPosition]
            CalendarHelper.addEntry(this, title, cat, selectedYear, selectedMonth, selectedDay)
            etEntryTitle.text.clear(); refreshNextEvent(); calView.invalidate(); SkedarWidgetProvider.updateAllWidgets(this)
            Toast.makeText(this, "Saved $cat: $title", Toast.LENGTH_SHORT).show()
        }

        if (prefs.getString("shape", "HORIZONTAL") == "VERTICAL") rgShapes.check(R.id.rb_vertical) else rgShapes.check(R.id.rb_horizontal)
        sbOpacity.progress = prefs.getInt("opacity", 25); tvAlphaLabel.text = "BACKGROUND OPACITY: ${sbOpacity.progress}%"
        sbScale.progress = prefs.getInt("scale", 100); tvScaleLabel.text = "CALENDAR TEXT SCALE: ${sbScale.progress}%"
        cbShowEvents.isChecked = prefs.getBoolean("show_events", true); cbShowHolidays.isChecked = prefs.getBoolean("show_holidays", true); cbDailyReminder.isChecked = prefs.getBoolean("daily_reminder", true)

        sbOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { tvAlphaLabel.text = "BACKGROUND OPACITY: $p%" }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })
        sbScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { tvScaleLabel.text = "CALENDAR TEXT SCALE: $p%" }; override fun onStartTrackingTouch(s: SeekBar?) {}; override fun onStopTrackingTouch(s: SeekBar?) {} })

        findViewById<Button>(R.id.btn_apply).setOnClickListener {
            val sel = if (rgShapes.checkedRadioButtonId == R.id.rb_vertical) "VERTICAL" else "HORIZONTAL"
            prefs.edit().putString("shape", sel).putInt("opacity", sbOpacity.progress).putInt("scale", sbScale.progress)
                .putString("text_color", colorOptions[spTextColor.selectedItemPosition].second)
                .putBoolean("show_events", cbShowEvents.isChecked).putBoolean("show_holidays", cbShowHolidays.isChecked)
                .putBoolean("daily_reminder", cbDailyReminder.isChecked).apply()
            calView.invalidate(); SkedarWidgetProvider.updateAllWidgets(this); DailyReminderReceiver.scheduleDaily8AM(this)
            settingsPanel.visibility = View.GONE
            Toast.makeText(this, "Skedulr updated ($sel)", Toast.LENGTH_SHORT).show()
        }

        val perms = mutableListOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissionsLauncher.launch(perms.toTypedArray())
        DailyReminderReceiver.scheduleDaily8AM(this)

        if (intent?.data?.host == "next") {
            tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) { tts?.language = Locale.getDefault(); tts?.speak(CalendarHelper.getNextEventSummary(this).replace("\n", ". "), TextToSpeech.QUEUE_FLUSH, null, "skedar_next") } }
        }
    }

    override fun onResume() {
        super.onResume()
        val now = Calendar.getInstance()
        selectedYear = now.get(Calendar.YEAR); selectedMonth = now.get(Calendar.MONTH); selectedDay = now.get(Calendar.DAY_OF_MONTH)
        findViewById<Button>(R.id.btn_pick_date).text = "$selectedDay/${selectedMonth + 1}/$selectedYear"
        findViewById<InteractiveCalendarView>(R.id.interactive_calendar).monthOffset = 0
        getSharedPreferences("skedar_prefs", MODE_PRIVATE).edit().putInt("month_offset", 0).apply()
        SkedarWidgetProvider.updateAllWidgets(this)
    }

    override fun onStop() {
        super.onStop()
        getSharedPreferences("skedar_prefs", MODE_PRIVATE).edit().putInt("month_offset", 0).apply()
        SkedarWidgetProvider.updateAllWidgets(this)
    }

    private fun refreshNextEvent() { findViewById<TextView>(R.id.tv_next_event).text = CalendarHelper.getNextEventSummary(this) }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}
