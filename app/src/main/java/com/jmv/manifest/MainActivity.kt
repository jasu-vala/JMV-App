package com.jmv.manifest

import android.Manifest
import android.app.DatePickerDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jmv.manifest.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    companion object {
        // APNA GOOGLE APPS SCRIPT WEB APP URL YAHAN PASTE KAREIN:
        private const val SCRIPT_URL = "https://script.google.com/macros/s/AKfycbysdfQ8WwqirwioYINJNa5R4kFhaUSESKSaZEWSI9GPmWhqU8bP8VOV_Y2Fx2j192nI_A/exec"
    }

    private lateinit var binding: ActivityMainBinding
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private var loggedInUser: String = ""
    private var userRole: String = "User"
    private var isEditMode: Boolean = false
    private var originalManifestNo: String = ""
    private var tempPhotoFile: File? = null
    private var tempPhotoUri: Uri? = null
    private var currentReportDate: String = ""
    private var currentReportRecords: List<JSONObject> = emptyList()

    private var notifPollingJob: Job? = null
    private var latestNotifications: List<JSONObject> = emptyList()
    private val shownNotifIds = mutableSetOf<String>()

    private val requestNotifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val requestCameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera() else toast("Camera permission required!")
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            if (success && tempPhotoUri != null) {
                runOcrOnUri(tempPhotoUri!!, deleteAfter = true)
            } else {
                deleteTempPhoto()
            }
        }

    private val pickGalleryLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) {
                runOcrOnUri(uri, deleteAfter = false)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupDropdowns()
        setupDateAndTimePickers()
        setupWeightAutoCalc()
        setupListeners()
        resetFormDefaults()
    }

    private fun setupDropdowns() {
        binding.actvVehicleType.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, arrayOf("Truck", "Tanker"))
        )
        binding.actvConsistency.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, arrayOf("Solid", "S-Solid", "Liquid"))
        )
    }

    private fun setupDateAndTimePickers() {
        binding.etReceivedDate.setOnClickListener { showDatePicker(binding.etReceivedDate) }
        binding.etManifestDate.setOnClickListener { showDatePicker(binding.etManifestDate) }
        binding.etReportDate.setOnClickListener { showDatePicker(binding.etReportDate) }

        binding.etReportingTime.setOnClickListener { show24HrTimePicker(binding.etReportingTime) }
        binding.etGateInTime.setOnClickListener { show24HrTimePicker(binding.etGateInTime) }
        binding.etGateOutTime.setOnClickListener { show24HrTimePicker(binding.etGateOutTime) }
    }

    private fun setupWeightAutoCalc() {
        val calcNet = {
            val gross = binding.etGrossWeight.text.toString().trim().toDoubleOrNull()
            val tare = binding.etTareWeight.text.toString().trim().toDoubleOrNull()
            if (gross != null && tare != null) {
                val net = (gross - tare).coerceAtLeast(0.0)
                binding.etNetWeight.setText(String.format(Locale.US, "%.3f", net))
            }
        }
        binding.etGrossWeight.doAfterTextChanged { calcNet() }
        binding.etTareWeight.doAfterTextChanged { calcNet() }
    }

    private fun setupListeners() {
        binding.btnLogin.setOnClickListener { performLogin() }
        binding.btnLoginHelp.setOnClickListener { showLoginHelpDialog() }

        binding.welcomeOverlay.setOnClickListener {
            binding.fireworkView.stopFireworks()
            binding.welcomeOverlay.visibility = View.GONE
        }

        binding.btnAdminNotif.setOnClickListener { showAdminNotificationsDialog() }
        binding.btnChangePass.setOnClickListener { showChangePasswordDialog() }
        binding.btnLogout.setOnClickListener {
            stopAdminPolling()
            loggedInUser = ""
            userRole = "User"
            binding.btnAdminNotif.visibility = View.GONE
            binding.mainLayout.visibility = View.GONE
            binding.loginLayout.visibility = View.VISIBLE
            binding.etLoginPass.setText("")
        }

        binding.btnTabEntry.setOnClickListener { switchTab(showEntry = true) }
        binding.btnTabReport.setOnClickListener { switchTab(showEntry = false) }

        binding.btnScanCamera.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED
            ) {
                launchCamera()
            } else {
                requestCameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        binding.btnScanGallery.setOnClickListener { pickGalleryLauncher.launch("image/*") }

        binding.btnSearchManifest.setOnClickListener { searchByManifestNo() }
        binding.btnDeleteManifest.setOnClickListener { confirmDeleteManifest() }
        binding.btnClearForm.setOnClickListener {
            resetFormDefaults()
            toast("Form cleared")
        }

        binding.btnSubmit.setOnClickListener { submitRecord() }
        binding.btnFetchReport.setOnClickListener { fetchReportByDate() }
        binding.btnDownloadPdf.setOnClickListener { downloadReportPdf() }
    }

    private fun switchTab(showEntry: Boolean) {
        if (showEntry) {
            binding.entryContainer.visibility = View.VISIBLE
            binding.reportContainer.visibility = View.GONE
            binding.btnTabEntry.setBackgroundColor(Color.WHITE)
            binding.btnTabEntry.setTextColor(Color.parseColor("#1A237E"))
            binding.btnTabReport.setBackgroundColor(Color.parseColor("#3949AB"))
            binding.btnTabReport.setTextColor(Color.WHITE)
        } else {
            binding.entryContainer.visibility = View.GONE
            binding.reportContainer.visibility = View.VISIBLE
            binding.btnTabReport.setBackgroundColor(Color.WHITE)
            binding.btnTabReport.setTextColor(Color.parseColor("#1A237E"))
            binding.btnTabEntry.setBackgroundColor(Color.parseColor("#3949AB"))
            binding.btnTabEntry.setTextColor(Color.WHITE)
            if (binding.etReportDate.text.isNullOrBlank()) {
                binding.etReportDate.setText(todayDateStr())
            }
        }
    }

    // ==================== LOGIN, HELP & FIREWORKS ====================
    private fun showLoginHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle("Help")
            .setMessage(
                "If you forgot your username or password!\n" +
                "Feel free and contact your admin\n" +
                "Mr. JASHU VALA\n" +
                "Mo.No. 9726319888 or 8200389894"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun performLogin() {
        val user = binding.etLoginUser.text.toString().trim()
        val pass = binding.etLoginPass.text.toString().trim()
        if (user.isEmpty() || pass.isEmpty()) {
            toast("Please enter Username and Password")
            return
        }
        binding.loginProgress.visibility = View.VISIBLE
        binding.btnLogin.isEnabled = false

        lifecycleScope.launch {
            val res = postJson(JSONObject().apply {
                put("action", "login")
                put("username", user)
                put("password", pass)
            })
            binding.loginProgress.visibility = View.GONE
            binding.btnLogin.isEnabled = true

            if (res.optString("status") == "success") {
                loggedInUser = res.optString("username", user)
                userRole = res.optString("role", "User")
                val roleTag = if (userRole.equals("Admin", ignoreCase = true)) " (Admin)" else ""
                binding.tvTopUser.text = "JMV  |  $loggedInUser$roleTag"
                binding.loginLayout.visibility = View.GONE
                binding.mainLayout.visibility = View.VISIBLE
                resetFormDefaults()
                showWelcomeFireworks(loggedInUser)

                if (userRole.equals("Admin", ignoreCase = true)) {
                    binding.btnAdminNotif.visibility = View.VISIBLE
                    askNotificationPermissionIfNeeded()
                    startAdminPolling()
                } else {
                    binding.btnAdminNotif.visibility = View.GONE
                    stopAdminPolling()
                }
            } else {
                toast(res.optString("message", "Login failed"))
            }
        }
    }

    private fun showWelcomeFireworks(username: String) {
        binding.tvWelcomeTitle.text = "Welcome To XGN Manifest Reader"
        binding.tvWelcomeUser.text = "Hi $username"
        binding.welcomeOverlay.visibility = View.VISIBLE
        binding.fireworkView.startFireworks()

        lifecycleScope.launch {
            delay(3300)
            binding.fireworkView.stopFireworks()
            binding.welcomeOverlay.visibility = View.GONE
        }
    }

    // ==================== CHANGE PASSWORD ====================
    private fun showChangePasswordDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        val etOld = EditText(this).apply {
            hint = "Current Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etNew = EditText(this).apply {
            hint = "New Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(etOld)
        layout.addView(etNew)

        AlertDialog.Builder(this)
            .setTitle("Change Password ($loggedInUser)")
            .setMessage("Username change nahi kiya ja sakta. Sirf password update hoga.")
            .setView(layout)
            .setPositiveButton("Update") { _, _ ->
                val oldP = etOld.text.toString().trim()
                val newP = etNew.text.toString().trim()
                if (oldP.isEmpty() || newP.isEmpty()) {
                    toast("Both fields required")
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = postJson(JSONObject().apply {
                        put("action", "changePassword")
                        put("username", loggedInUser)
                        put("oldPassword", oldP)
                        put("newPassword", newP)
                    })
                    toast(res.optString("message", "Done"))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ==================== CAMERA OCR & AUTO-DELETE ====================
    private fun launchCamera() {
        deleteTempPhoto()
        val file = File.createTempFile("jmv_scan_", ".jpg", cacheDir)
        tempPhotoFile = file
        tempPhotoUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        takePictureLauncher.launch(tempPhotoUri)
    }

    private fun runOcrOnUri(uri: Uri, deleteAfter: Boolean) {
        binding.tvScanStatus.text = "Scanning manifest... please wait"
        try {
            val image = InputImage.fromFilePath(this, uri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val parsed = ManifestParser.parse(visionText)
                    fillFormFromOcr(parsed)
                    binding.tvScanStatus.text = if (deleteAfter) {
                        "Data extracted! Captured photo automatically deleted."
                    } else {
                        "Data extracted from image! Verify & submit."
                    }
                    toast("Data extracted! Please verify fields.")
                }
                .addOnFailureListener { e ->
                    binding.tvScanStatus.text = "OCR Error: ${e.message}"
                    toast("Scan failed: ${e.message}")
                }
                .addOnCompleteListener {
                    if (deleteAfter) deleteTempPhoto()
                }
        } catch (e: Exception) {
            if (deleteAfter) deleteTempPhoto()
            toast("Could not read image: ${e.message}")
        }
    }

    private fun deleteTempPhoto() {
        try {
            tempPhotoFile?.let { if (it.exists()) it.delete() }
            tempPhotoFile = null
            tempPhotoUri = null
        } catch (_: Exception) { }
    }

    private fun fillFormFromOcr(p: ParsedManifest) {
        if (p.manifestNo.isNotBlank()) binding.etManifestNo.setText(p.manifestNo)
        if (p.manifestDate.isNotBlank()) binding.etManifestDate.setText(p.manifestDate)
        if (p.senderName.isNotBlank()) binding.etSenderName.setText(p.senderName)
        if (p.pcbId.isNotBlank()) binding.etPcbId.setText(p.pcbId)
        if (p.vehicleNo.isNotBlank()) binding.etVehicleNo.setText(p.vehicleNo)
        if (p.vehicleType.isNotBlank()) binding.actvVehicleType.setText(p.vehicleType, false)
        if (p.wasteCode.isNotBlank()) binding.etWasteCode.setText(p.wasteCode)
        if (p.wasteType.isNotBlank()) binding.etWasteType.setText(p.wasteType)
        if (p.weightInMt.isNotBlank()) binding.etWeight.setText(p.weightInMt)
        if (p.consistency.isNotBlank()) binding.actvConsistency.setText(p.consistency, false)
        if (p.transporterName.isNotBlank()) binding.etTransporterName.setText(p.transporterName)
        if (p.driverName.isNotBlank()) binding.etDriverName.setText(p.driverName)
        if (p.driverMobile.isNotBlank()) binding.etDriverMobile.setText(p.driverMobile)
        if (p.remarks.isNotBlank()) binding.etRemarks.setText(p.remarks)
        if (binding.etReceivedDate.text.isNullOrBlank()) {
            binding.etReceivedDate.setText(todayDateStr())
        }
        binding.etReportingTime.setText(currentTime24Hr())
    }

    // ==================== SUBMIT / UPDATE RECORD ====================
    private fun submitRecord() {
        val manifestNo = binding.etManifestNo.text.toString().trim()
        val receivedDate = binding.etReceivedDate.text.toString().trim()
        if (manifestNo.isEmpty() || receivedDate.isEmpty()) {
            toast("Received Date and Manifest No. are required")
            return
        }

        val driverMobile = binding.etDriverMobile.text.toString().filter { it.isDigit() }
        if (driverMobile.isNotEmpty() && driverMobile.length != 10) {
            toast("Driver Mo.No. must be exactly 10 digits!")
            binding.etDriverMobile.requestFocus()
            return
        }

        val senderProper = ManifestParser.toProperCase(binding.etSenderName.text.toString())
        val wasteTypeProper = ManifestParser.toProperCase(binding.etWasteType.text.toString())
        val transporterProper = ManifestParser.toProperCase(binding.etTransporterName.text.toString())
        val driverNameProper = ManifestParser.toProperCase(binding.etDriverName.text.toString())
        val vehicleUpper = binding.etVehicleNo.text.toString().trim().uppercase()
        val pcbNumeric = binding.etPcbId.text.toString().filter { it.isDigit() }
        val reportingTime = binding.etReportingTime.text.toString().trim().ifEmpty { currentTime24Hr() }

        binding.submitProgress.visibility = View.VISIBLE
        binding.btnSubmit.isEnabled = false

        lifecycleScope.launch {
            val res = postJson(JSONObject().apply {
                put("action", "submitRecord")
                put("isEdit", isEditMode)
                put("originalManifestNo", originalManifestNo)
                put("username", loggedInUser)
                put("receivedDate", receivedDate)
                put("senderName", senderProper)
                put("manifestNo", manifestNo)
                put("vehicleNo", vehicleUpper)
                put("vehicleType", binding.actvVehicleType.text.toString().trim())
                put("wasteCode", binding.etWasteCode.text.toString().trim())
                put("wasteType", wasteTypeProper)
                put("weightInMt", binding.etWeight.text.toString().trim())
                put("consistency", binding.actvConsistency.text.toString().trim())
                put("pcbId", pcbNumeric)
                put("transporterName", transporterProper)
                put("manifestDate", binding.etManifestDate.text.toString().trim())
                put("reportingTime", reportingTime)
                put("gateInTime", binding.etGateInTime.text.toString().trim())
                put("gateOutTime", binding.etGateOutTime.text.toString().trim())
                put("remarks", binding.etRemarks.text.toString().trim())
                put("driverName", driverNameProper)
                put("driverMobile", driverMobile)
                put("grossWeight", binding.etGrossWeight.text.toString().trim())
                put("tareWeight", binding.etTareWeight.text.toString().trim())
                put("netWeight", binding.etNetWeight.text.toString().trim())
                put("ticketNo", binding.etTicketNo.text.toString().trim())
            })

            binding.submitProgress.visibility = View.GONE
            binding.btnSubmit.isEnabled = true

            if (res.optString("status") == "success") {
                toast(res.optString("message", "Saved!"))
                resetFormDefaults()
            } else if (res.optBoolean("duplicate", false)) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Duplicate Manifest No.")
                    .setMessage(res.optString("message", "Ye Manifest No. pehle se maujood hai."))
                    .setPositiveButton("Load to Edit") { _, _ -> searchByManifestNo(manifestNo) }
                    .setNegativeButton("OK", null)
                    .show()
            } else {
                toast(res.optString("message", "Submit failed"))
            }
        }
    }

    // ==================== SEARCH & DELETE ====================
    private fun searchByManifestNo(manualNo: String? = null) {
        val mNo = (manualNo ?: binding.etSearchManifest.text.toString()).trim()
        if (mNo.isEmpty()) {
            toast("Enter Manifest No. to search")
            return
        }
        binding.submitProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val res = postJson(JSONObject().apply {
                put("action", "searchManifest")
                put("manifestNo", mNo)
            })
            binding.submitProgress.visibility = View.GONE

            if (res.optString("status") == "success") {
                val rec = res.getJSONObject("record")
                isEditMode = true
                originalManifestNo = rec.optString("manifestNo")
                binding.tvEditModeBanner.visibility = View.VISIBLE
                binding.tvEditModeBanner.text = "Editing Manifest No: $originalManifestNo (Update par Sr. No. change nahi hoga)"
                binding.btnSubmit.text = "UPDATE RECORD"

                binding.etSearchManifest.setText(originalManifestNo)
                binding.etReceivedDate.setText(rec.optString("receivedDate"))
                binding.etManifestDate.setText(rec.optString("manifestDate"))
                binding.etManifestNo.setText(rec.optString("manifestNo"))
                binding.etPcbId.setText(rec.optString("pcbId"))
                binding.etSenderName.setText(rec.optString("senderName"))
                binding.etVehicleNo.setText(rec.optString("vehicleNo"))
                binding.actvVehicleType.setText(rec.optString("vehicleType"), false)
                binding.etWasteCode.setText(rec.optString("wasteCode"))
                binding.etWasteType.setText(rec.optString("wasteType"))
                binding.etWeight.setText(rec.optString("weightInMt"))
                binding.actvConsistency.setText(rec.optString("consistency"), false)
                binding.etTransporterName.setText(rec.optString("transporterName"))
                binding.etDriverName.setText(rec.optString("driverName"))
                binding.etDriverMobile.setText(rec.optString("driverMobile"))
                binding.etGrossWeight.setText(rec.optString("grossWeight"))
                binding.etTareWeight.setText(rec.optString("tareWeight"))
                binding.etNetWeight.setText(rec.optString("netWeight"))
                binding.etTicketNo.setText(rec.optString("ticketNo"))
                binding.etReportingTime.setText(rec.optString("reportingTime"))
                binding.etGateInTime.setText(rec.optString("gateInTime"))
                binding.etGateOutTime.setText(rec.optString("gateOutTime"))
                binding.etRemarks.setText(rec.optString("remarks"))

                switchTab(showEntry = true)
                toast("Record loaded!")
            } else {
                toast(res.optString("message", "Not found"))
            }
        }
    }

    private fun confirmDeleteManifest() {
        val mNo = binding.etSearchManifest.text.toString().trim()
            .ifEmpty { binding.etManifestNo.text.toString().trim() }
        if (mNo.isEmpty()) {
            toast("Enter Manifest No. to delete")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete Record")
            .setMessage("Kya aap Manifest No. $mNo ko permanently delete karna chahte hain?")
            .setPositiveButton("Delete") { _, _ ->
                binding.submitProgress.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val res = postJson(JSONObject().apply {
                        put("action", "deleteManifest")
                        put("manifestNo", mNo)
                        put("username", loggedInUser)
                    })
                    binding.submitProgress.visibility = View.GONE
                    toast(res.optString("message", "Done"))
                    if (res.optString("status") == "success") {
                        resetFormDefaults()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ==================== VIEW REPORT & DOWNLOAD PDF ====================
    private fun fetchReportByDate() {
        val dateStr = binding.etReportDate.text.toString().trim()
        if (dateStr.isEmpty()) {
            toast("Enter Date (DD.MM.YYYY)")
            return
        }
        binding.reportProgress.visibility = View.VISIBLE
        binding.reportTableLayout.removeAllViews()
        currentReportDate = dateStr
        currentReportRecords = emptyList()

        lifecycleScope.launch {
            val res = postJson(JSONObject().apply {
                put("action", "viewByDate")
                put("date", dateStr)
            })
            binding.reportProgress.visibility = View.GONE

            if (res.optString("status") == "success") {
                val arr = res.getJSONArray("records")
                val list = mutableListOf<JSONObject>()
                binding.tvReportCount.text = "Date: $dateStr  |  Total: ${arr.length()} (Tap row to edit)"

                val headers = listOf(
                    "Sr.", "Manifest No.", "Sender Name", "PCB ID", "Vehicle No.",
                    "Type", "Waste Code", "Waste Type", "Weight(MT)", "Consistency",
                    "Transporter", "Driver Name", "Driver Mo.No.",
                    "Gross Wt", "Tare Wt", "Net Wt", "Ticket No.",
                    "Manifest Date", "Reporting", "Gate In", "Gate Out", "Remarks", "User"
                )
                binding.reportTableLayout.addView(buildTableRow(headers, isHeader = true, isEven = false))

                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(o)
                    val mNo = o.optString("manifestNo")
                    val values = listOf(
                        o.optString("srNo"), mNo, o.optString("senderName"), o.optString("pcbId"),
                        o.optString("vehicleNo"), o.optString("vehicleType"), o.optString("wasteCode"),
                        o.optString("wasteType"), o.optString("weightInMt"), o.optString("consistency"),
                        o.optString("transporterName"), o.optString("driverName"), o.optString("driverMobile"),
                        o.optString("grossWeight"), o.optString("tareWeight"), o.optString("netWeight"),
                        o.optString("ticketNo"), o.optString("manifestDate"),
                        o.optString("reportingTime"), o.optString("gateInTime"),
                        o.optString("gateOutTime"), o.optString("remarks"), o.optString("username")
                    )
                    val row = buildTableRow(values, isHeader = false, isEven = i % 2 == 0)
                    row.setOnClickListener { searchByManifestNo(mNo) }
                    binding.reportTableLayout.addView(row)
                }
                currentReportRecords = list
            } else {
                toast(res.optString("message", "Could not fetch report"))
            }
        }
    }

    private fun downloadReportPdf() {
        if (currentReportRecords.isEmpty()) {
            toast("Pehle Reporting Date select karke View par click karein!")
            return
        }
        binding.reportProgress.visibility = View.VISIBLE
        binding.btnDownloadPdf.isEnabled = false

        lifecycleScope.launch {
            val (ok, msg) = withContext(Dispatchers.IO) {
                PdfReportGenerator.generateAndSavePdf(
                    this@MainActivity,
                    currentReportDate,
                    currentReportRecords
                )
            }
            binding.reportProgress.visibility = View.GONE
            binding.btnDownloadPdf.isEnabled = true

            if (ok) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("PDF Downloaded")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            } else {
                toast(msg)
            }
        }
    }

    private fun buildTableRow(cells: List<String>, isHeader: Boolean, isEven: Boolean): TableRow {
        val row = TableRow(this)
        row.setBackgroundColor(
            when {
                isHeader -> Color.parseColor("#1A237E")
                isEven -> Color.parseColor("#FFFFFF")
                else -> Color.parseColor("#EEF2FA")
            }
        )
        for (text in cells) {
            val tv = TextView(this).apply {
                this.text = text
                setPadding(24, 18, 24, 18)
                gravity = Gravity.START
                setTextColor(if (isHeader) Color.WHITE else Color.parseColor("#212121"))
                textSize = if (isHeader) 13f else 12.5f
                if (isHeader) setTypeface(null, Typeface.BOLD)
            }
            row.addView(tv)
        }
        return row
    }

    // ==================== ADMIN DELETE NOTIFICATIONS ====================
    private fun askNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun startAdminPolling() {
        stopAdminPolling()
        notifPollingJob = lifecycleScope.launch {
            while (isActive) {
                checkAdminNotifications()
                delay(20000)
            }
        }
    }

    private fun stopAdminPolling() {
        notifPollingJob?.cancel()
        notifPollingJob = null
        latestNotifications = emptyList()
        shownNotifIds.clear()
    }

    private suspend fun checkAdminNotifications() {
        val res = postJson(JSONObject().apply {
            put("action", "getNotifications")
        })
        if (res.optString("status") == "success") {
            val arr = res.optJSONArray("notifications") ?: return
            val list = mutableListOf<JSONObject>()
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i)
                list.add(n)
                val id = n.optString("id")
                if (id.isNotBlank() && !shownNotifIds.contains(id)) {
                    shownNotifIds.add(id)
                    showSystemDeleteNotification(
                        deletedBy = n.optString("deletedBy"),
                        manifestNo = n.optString("manifestNo"),
                        vehicleNo = n.optString("vehicleNo")
                    )
                }
            }
            latestNotifications = list
            if (list.isNotEmpty()) {
                binding.btnAdminNotif.text = "Alerts (${list.size})"
                binding.btnAdminNotif.setBackgroundColor(Color.parseColor("#D32F2F"))
            } else {
                binding.btnAdminNotif.text = "Alerts"
                binding.btnAdminNotif.setBackgroundColor(Color.parseColor("#FF6F00"))
            }
        }
    }

    private fun showSystemDeleteNotification(deletedBy: String, manifestNo: String, vehicleNo: String) {
        val channelId = "jmv_admin_delete_alerts"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Admin Delete Alerts",
                NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)
        }

        val notif = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher_jmv)
            .setContentTitle("Record Deleted by $deletedBy")
            .setContentText("Manifest No: $manifestNo | Vehicle: $vehicleNo")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        manager.notify((System.currentTimeMillis() % 100000).toInt(), notif)
    }

    private fun showAdminNotificationsDialog() {
        if (latestNotifications.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Admin Alerts")
                .setMessage("Koi naya delete notification nahi hai.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val sb = StringBuilder()
        for (n in latestNotifications) {
            sb.append("• Manifest No: ").append(n.optString("manifestNo")).append("\n")
            sb.append("  Deleted By: ").append(n.optString("deletedBy")).append("\n")
            sb.append("  Vehicle: ").append(n.optString("vehicleNo"))
                .append(" | Sender: ").append(n.optString("senderName")).append("\n")
            sb.append("  Time: ").append(n.optString("timestamp")).append("\n\n")
        }

        AlertDialog.Builder(this)
            .setTitle("Deleted Records (${latestNotifications.size})")
            .setMessage(sb.toString().trim())
            .setPositiveButton("Mark All Read") { _, _ ->
                lifecycleScope.launch {
                    postJson(JSONObject().apply { put("action", "markNotificationsRead") })
                    latestNotifications = emptyList()
                    binding.btnAdminNotif.text = "Alerts"
                    binding.btnAdminNotif.setBackgroundColor(Color.parseColor("#FF6F00"))
                    toast("Alerts cleared")
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ==================== HELPERS ====================
    private fun resetFormDefaults() {
        isEditMode = false
        originalManifestNo = ""
        binding.tvEditModeBanner.visibility = View.GONE
        binding.btnSubmit.text = "SUBMIT TO SHEET"
        binding.etSearchManifest.setText("")
        binding.etReceivedDate.setText(todayDateStr())
        binding.etManifestDate.setText("")
        binding.etManifestNo.setText("")
        binding.etPcbId.setText("")
        binding.etSenderName.setText("")
        binding.etVehicleNo.setText("")
        binding.actvVehicleType.setText("", false)
        binding.etWasteCode.setText("")
        binding.etWasteType.setText("")
        binding.etWeight.setText("")
        binding.actvConsistency.setText("", false)
        binding.etTransporterName.setText("")
        binding.etDriverName.setText("")
        binding.etDriverMobile.setText("")
        binding.etGrossWeight.setText("")
        binding.etTareWeight.setText("")
        binding.etNetWeight.setText("")
        binding.etTicketNo.setText("")
        binding.etReportingTime.setText(currentTime24Hr())
        binding.etGateInTime.setText("")
        binding.etGateOutTime.setText("")
        binding.etRemarks.setText("")
    }

    private fun showDatePicker(target: EditText) {
        val cal = Calendar.getInstance()
        DatePickerDialog(this, { _, y, m, d ->
            target.setText(String.format(Locale.US, "%02d.%02d.%04d", d, m + 1, y))
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun show24HrTimePicker(target: EditText) {
        val cal = Calendar.getInstance()
        TimePickerDialog(this, { _, h, min ->
            target.setText(String.format(Locale.US, "%02d:%02d", h, min))
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
    }

    private fun todayDateStr(): String =
        SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date())

    private fun currentTime24Hr(): String =
        SimpleDateFormat("HH:mm", Locale.US).format(Date())

    private suspend fun postJson(bodyObj: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val request = Request.Builder()
                .url(SCRIPT_URL)
                .post(bodyObj.toString().toRequestBody(mediaType))
                .build()
            httpClient.newCall(request).execute().use { response ->
                val respStr = response.body?.string() ?: "{}"
                JSONObject(respStr)
            }
        } catch (e: Exception) {
            JSONObject().apply {
                put("status", "error")
                put("message", "Network Error: ${e.message}")
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAdminPolling()
        deleteTempPhoto()
    }
}
