package com.jmv.manifest

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

object PdfReportGenerator {

    private const val PAGE_WIDTH = 842
    private const val PAGE_HEIGHT = 595
    private const val MARGIN_X = 18f
    private const val MARGIN_TOP = 24f
    private const val MARGIN_BOTTOM = 24f

    private val headers = listOf(
        "Reporting Date", "Sr. No.", "Manifest No.", "Sender Name",
        "Vehicle No.", "Vehicle Type", "Weight In MT.", "Transporter Name",
        "Reporting Time", "Driver Name", "Driver Mo.No.", "Gate In Time",
        "Gate Out Time", "Gross Weight (Mt.)", "Tare Weight (Mt.)",
        "Net Weight (Mt.)", "Ticket No."
    )

    // Total width = 796f (A4 Landscape 842 - 36 margin = 806f me cleanly fit hoga)
    private val colWidths = floatArrayOf(
        44f, // 0. Reporting Date
        22f, // 1. Sr. No.
        48f, // 2. Manifest No.
        86f, // 3. Sender Name
        52f, // 4. Vehicle No.
        36f, // 5. Vehicle Type
        38f, // 6. Weight In MT.
        78f, // 7. Transporter Name
        36f, // 8. Reporting Time
        62f, // 9. Driver Name
        50f, // 10. Driver Mo.No.
        36f, // 11. Gate In Time
        36f, // 12. Gate Out Time
        42f, // 13. Gross Weight (Mt.)
        42f, // 14. Tare Weight (Mt.)
        42f, // 15. Net Weight (Mt.)
        46f  // 16. Ticket No.
    )

    fun generateAndSavePdf(
        context: Context,
        reportDate: String,
        records: List<JSONObject>
    ): Pair<Boolean, String> {
        val pdfDocument = PdfDocument()
        try {
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1A237E")
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 12f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = 8.5f
                typeface = Typeface.DEFAULT
            }
            val headerBgPaint = Paint().apply {
                color = Color.parseColor("#1A237E")
                style = Paint.Style.FILL
            }
            val altRowBgPaint = Paint().apply {
                color = Color.parseColor("#F3F6FC")
                style = Paint.Style.FILL
            }
            val borderPaint = Paint().apply {
                color = Color.parseColor("#B0BEC5")
                style = Paint.Style.STROKE
                strokeWidth = 0.7f
            }
            val headerTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 7.0f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val cellTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#212121")
                textSize = 7.0f
                typeface = Typeface.DEFAULT
            }
            val signPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 10f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val signLinePaint = Paint().apply {
                color = Color.BLACK
                strokeWidth = 0.9f
            }

            var pageNumber = 1
            var pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            var page = pdfDocument.startPage(pageInfo)
            var canvas = page.canvas

            fun drawPageHeader(c: Canvas, pNum: Int): Float {
                var y = MARGIN_TOP + 12f
                c.drawText("Detox India Pvt. Ltd. Kutch", PAGE_WIDTH / 2f, y, titlePaint)
                y += 16f
                c.drawText("Security Register Log Sheet", PAGE_WIDTH / 2f, y, subTitlePaint)
                y += 14f

                metaPaint.textAlign = Paint.Align.LEFT
                c.drawText("Reporting Date: $reportDate   |   Total Vehicles: ${records.size}", MARGIN_X, y, metaPaint)
                metaPaint.textAlign = Paint.Align.RIGHT
                c.drawText("Page $pNum", PAGE_WIDTH - MARGIN_X, y, metaPaint)
                y += 8f

                val headerHeight = drawTableRow(c, y, headers, headerTextPaint, headerBgPaint, borderPaint, true)
                return y + headerHeight
            }

            var currentY = drawPageHeader(canvas, pageNumber)

            for (i in records.indices) {
                val o = records[i]
                val rowValues = listOf(
                    o.optString("receivedDate").ifBlank { reportDate },
                    o.optString("srNo"),
                    o.optString("manifestNo"),
                    o.optString("senderName"),
                    o.optString("vehicleNo"),
                    o.optString("vehicleType"),
                    o.optString("weightInMt"),
                    o.optString("transporterName"),
                    o.optString("reportingTime"),
                    o.optString("driverName"),
                    o.optString("driverMobile"),
                    o.optString("gateInTime"),
                    o.optString("gateOutTime"),
                    o.optString("grossWeight"),
                    o.optString("tareWeight"),
                    o.optString("netWeight"),
                    o.optString("ticketNo")
                )

                val neededHeight = measureRowHeight(rowValues, cellTextPaint)
                val maxContentY = PAGE_HEIGHT - MARGIN_BOTTOM - 45f

                if (currentY + neededHeight > maxContentY) {
                    pdfDocument.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                    page = pdfDocument.startPage(pageInfo)
                    canvas = page.canvas
                    currentY = drawPageHeader(canvas, pageNumber)
                }

                val bg = if (i % 2 == 1) altRowBgPaint else null
                currentY += drawTableRow(canvas, currentY, rowValues, cellTextPaint, bg, borderPaint, false)
            }

            val signY = PAGE_HEIGHT - MARGIN_BOTTOM - 8f
            val signRightX = PAGE_WIDTH - MARGIN_X - 6f
            canvas.drawLine(signRightX - 110f, signY - 16f, signRightX, signY - 16f, signLinePaint)
            canvas.drawText("Security Sign", signRightX - 18f, signY, signPaint)

            pdfDocument.finishPage(page)

            val safeDate = reportDate.replace(".", "-").replace("/", "-").ifBlank { "Report" }
            val fileName = "Security_Register_$safeDate.pdf"

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return Pair(false, "PDF create nahi ho paya.")
                resolver.openOutputStream(uri)?.use { out -> pdfDocument.writeTo(out) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                Pair(true, "PDF Downloads folder me save ho gaya:\n$fileName")
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out -> pdfDocument.writeTo(out) }
                Pair(true, "PDF save ho gaya:\n${outFile.absolutePath}")
            }
        } catch (e: Exception) {
            return Pair(false, "PDF Error: ${e.message}")
        } finally {
            pdfDocument.close()
        }
    }

    private fun measureRowHeight(cells: List<String>, textPaint: TextPaint): Float {
        var maxH = 18f
        val pad = 3
        for (i in cells.indices) {
            val w = (colWidths[i].toInt() - pad * 2).coerceAtLeast(10)
            val layout = StaticLayout.Builder.obtain(cells[i], 0, cells[i].length, textPaint, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
            val h = layout.height + 8f
            if (h > maxH) maxH = h
        }
        return maxH
    }

    private fun drawTableRow(
        canvas: Canvas,
        topY: Float,
        cells: List<String>,
        textPaint: TextPaint,
        bgPaint: Paint?,
        borderPaint: Paint,
        isHeader: Boolean
    ): Float {
        val rowHeight = measureRowHeight(cells, textPaint).coerceAtLeast(if (isHeader) 24f else 18f)
        val totalWidth = colWidths.sum()
        if (bgPaint != null) {
            canvas.drawRect(MARGIN_X, topY, MARGIN_X + totalWidth, topY + rowHeight, bgPaint)
        }
        var x = MARGIN_X
        val pad = 3
        for (i in cells.indices) {
            val colW = colWidths[i]
            canvas.drawRect(x, topY, x + colW, topY + rowHeight, borderPaint)

            val innerW = (colW.toInt() - pad * 2).coerceAtLeast(10)
            // Sender Name (3), Transporter Name (7), Driver Name (9) left-aligned; baaki centered
            val alignment = if (isHeader || i !in listOf(3, 7, 9)) {
                Layout.Alignment.ALIGN_CENTER
            } else {
                Layout.Alignment.ALIGN_NORMAL
            }
            val layout = StaticLayout.Builder.obtain(cells[i], 0, cells[i].length, textPaint, innerW)
                .setAlignment(alignment)
                .setIncludePad(false)
                .build()

            val textTop = topY + (rowHeight - layout.height) / 2f
            canvas.save()
            canvas.translate(x + pad, textTop)
            layout.draw(canvas)
            canvas.restore()
            x += colW
        }
        return rowHeight
    }
}
