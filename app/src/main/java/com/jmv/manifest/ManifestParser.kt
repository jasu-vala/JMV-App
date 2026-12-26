package com.jmv.manifest

import com.google.mlkit.vision.text.Text
import kotlin.math.abs

data class ParsedManifest(
    val manifestNo: String = "",
    val manifestDate: String = "",
    val senderName: String = "",
    val pcbId: String = "",
    val vehicleNo: String = "",
    val vehicleType: String = "",
    val wasteCode: String = "",
    val wasteType: String = "",
    val weightInMt: String = "",
    val consistency: String = "",
    val transporterName: String = "",
    val driverName: String = "",
    val driverMobile: String = "",
    val remarks: String = ""
)

object ManifestParser {

    fun parse(visionText: Text): ParsedManifest {
        val allLines = mutableListOf<Text.Line>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                if (line.boundingBox != null && line.text.isNotBlank()) {
                    allLines.add(line)
                }
            }
        }
        allLines.sortBy { it.boundingBox!!.top }

        val avgHeight = if (allLines.isNotEmpty()) {
            allLines.map { it.boundingBox!!.height() }.average().toInt().coerceAtLeast(16)
        } else 24
        val yTolerance = (avgHeight * 0.65).toInt().coerceAtLeast(14)

        val rows = mutableListOf<MutableList<Text.Line>>()
        for (line in allLines) {
            val cy = line.boundingBox!!.centerY()
            val matchedRow = rows.lastOrNull { row ->
                val rowCy = row.map { it.boundingBox!!.centerY() }.average()
                abs(cy - rowCy) <= yTolerance
            }
            if (matchedRow != null) {
                matchedRow.add(line)
            } else {
                rows.add(mutableListOf(line))
            }
        }

        val rowStrings = rows.map { row ->
            row.sortedBy { it.boundingBox!!.left }
                .joinToString(" | ") { it.text.trim() }
        }
        val fullText = rowStrings.joinToString("\n")

        // 1. Manifest No.
        val manifestNo = Regex("(?i)Manifest\\s*No\\.?\\s*[:\\-|]?\\s*(\\d{4,12})")
            .find(fullText)?.groupValues?.get(1)?.trim() ?: ""

        // 2. Manifest Date -> DD.MM.YYYY
        val rawManifestDate = Regex("(?i)Manifest\\s*Date\\s*[:\\-|]?\\s*(\\d{1,2}\\s*[/\\.\\-]\\s*\\d{1,2}\\s*[/\\.\\-]\\s*\\d{2,4})")
            .find(fullText)?.groupValues?.get(1) ?: ""
        val manifestDate = normalizeDate(rawManifestDate)

        // 3. Sender Name & PCB ID
        var senderName = ""
        var pcbId = ""
        val senderIdx = rowStrings.indexOfFirst {
            it.contains("Sender Name", ignoreCase = true) &&
                !it.contains("stamp", ignoreCase = true)
        }
        if (senderIdx != -1) {
            val senderRow = rowStrings[senderIdx]
            var afterLabel = senderRow.replace(Regex("(?i).*?Sender\\s*Name\\s*[:\\-|]*\\s*"), "").trim()
            if (afterLabel.isBlank() && senderIdx + 1 < rowStrings.size) {
                afterLabel = rowStrings[senderIdx + 1].trim()
            }
            val bracketMatch = Regex("[\\[\\(]\\s*(\\d{3,8})\\s*[\\]\\)]").find(afterLabel)
            if (bracketMatch != null) {
                pcbId = bracketMatch.groupValues[1]
                afterLabel = afterLabel.replace(Regex("[\\-–—]*\\s*[\\[\\(]\\s*\\d{3,8}\\s*[\\]\\)]"), "").trim()
            }
            senderName = afterLabel.split("|").firstOrNull()?.trim()?.trimEnd('-', '–', '—') ?: ""
        }

        if (pcbId.isBlank()) {
            pcbId = Regex("(?i)GPCB\\s*ID\\s*[:\\-|]?\\s*(\\d{3,8})")
                .find(fullText)?.groupValues?.get(1)
                ?: Regex("(?i)Print\\s*by\\s*[:\\-|]?\\s*(\\d{3,8})")
                    .find(fullText)?.groupValues?.get(1)
                ?: ""
        }

        // 4. Vehicle Type
        var vehicleType = ""
        val typeRow = rowStrings.firstOrNull { it.contains("Type of Vehicle", ignoreCase = true) }
        if (typeRow != null) {
            vehicleType = when {
                typeRow.contains("Tanker", ignoreCase = true) -> "Tanker"
                typeRow.contains("Truck", ignoreCase = true) -> "Truck"
                else -> ""
            }
        }
        if (vehicleType.isBlank()) {
            vehicleType = when {
                fullText.contains("Effluent Manifest", ignoreCase = true) -> "Tanker"
                fullText.contains("Tanker", ignoreCase = true) -> "Tanker"
                fullText.contains("Truck", ignoreCase = true) -> "Truck"
                fullText.contains("Hazardous Waste Manifest", ignoreCase = true) -> "Truck"
                else -> ""
            }
        }

        // 5. Vehicle No.
        var vehicleNo = ""
        val vehRegex = Regex("(?i)\\b([A-Z]{2}\\s*\\d{1,2}\\s*[A-Z]{1,3}\\s*\\d{3,4})\\b")
        val vehRow = rowStrings.firstOrNull {
            it.contains("Vehicle no", ignoreCase = true) ||
                it.contains("Vehicle No", ignoreCase = true)
        }
        if (vehRow != null) {
            vehicleNo = vehRegex.find(vehRow)?.groupValues?.get(1)
                ?.replace("\\s+".toRegex(), "")?.uppercase() ?: ""
        }
        if (vehicleNo.isBlank()) {
            vehicleNo = vehRegex.find(fullText)?.groupValues?.get(1)
                ?.replace("\\s+".toRegex(), "")?.uppercase() ?: ""
        }

        // 6. Waste Code & Waste Type
        var wasteCode = ""
        var wasteType = ""
        val wasteDataRow = rowStrings.firstOrNull {
            (it.contains("Category", ignoreCase = true) && it.contains("|")) ||
                (it.contains("Waste Details", ignoreCase = true) &&
                    it.replace(Regex("(?i)Waste\\s*Details"), "").replace("|", "").trim().length > 3)
        }
        if (wasteDataRow != null) {
            val rawVal = wasteDataRow
                .replace(Regex("(?i)^.*?(?:Category|Waste\\s*Details)\\s*[:\\-|]*\\s*"), "")
                .replace("|", " ")
                .trim()

            val hazRegex = Regex("(?i)^(?:I{1,3}|IV|V|1)\\s*[~\\-]\\s*\\d+\\s*[~\\-]\\s*([A-Za-z]?\\d+(?:\\.\\d+)*)\\s*[~\\-]\\s*(.+)$")
            val hazMatch = hazRegex.find(rawVal)
            if (hazMatch != null) {
                wasteCode = hazMatch.groupValues[1].trim()
                wasteType = hazMatch.groupValues[2].trim().trimEnd('~', '-', ' ')
            } else {
                val parts = rawVal.split(Regex("[~]")).map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 2) {
                    wasteType = parts[0]
                    wasteCode = parts[1]
                } else {
                    val dashParts = rawVal.split(Regex("\\s*-\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
                    if (dashParts.size >= 2) {
                        wasteType = dashParts[0]
                        wasteCode = dashParts[1]
                    } else {
                        wasteType = rawVal
                    }
                }
            }
        }

        // 7. Weight in MT
        val weightInMt = Regex("(?i)Total\\s*Qty\\.?\\s*[:\\-|]?\\s*(\\d+(?:\\.\\d+)?)")
            .find(fullText)?.groupValues?.get(1)
            ?: Regex("(?i)(\\d+\\.\\d{1,4})\\s*(?:MT|KL)\\b")
                .find(fullText)?.groupValues?.get(1)
            ?: ""

        // 8. Consistency
        var consistency = ""
        val consRow = rowStrings.firstOrNull { it.contains("Consistency", ignoreCase = true) }
        if (consRow != null) {
            val afterCons = consRow.substringAfter("Consistency", "").trim()
            consistency = when {
                afterCons.contains("S-Solid", ignoreCase = true) ||
                    afterCons.contains("Semi", ignoreCase = true) -> "S-Solid"
                afterCons.contains("Solid", ignoreCase = true) -> "Solid"
                afterCons.contains("Liquid", ignoreCase = true) -> "Liquid"
                else -> ""
            }
        }
        if (consistency.isBlank() && vehicleType == "Tanker") {
            consistency = "Liquid"
        }

        // 9. Transporter Name
        var transporterName = ""
        val transIdx = rowStrings.indexOfFirst { it.contains("Transporter Details", ignoreCase = true) }
        if (transIdx != -1) {
            for (i in (transIdx + 1) until minOf(transIdx + 4, rowStrings.size)) {
                val r = rowStrings[i]
                if (r.contains("Name", ignoreCase = true) && !r.contains("Driver", ignoreCase = true)) {
                    var extracted = r.replace(Regex("(?i)^.*?Name\\s*[:\\-|]*\\s*"), "")
                    extracted = extracted.replace(Regex("(?i)\\|?\\s*Contact\\s*Details.*"), "")
                    extracted = extracted.replace(Regex("\\b\\d{10}\\b.*"), "")
                    transporterName = extracted.split("|").firstOrNull()?.trim() ?: ""
                    break
                }
            }
        }

        // 10. Driver Name & Driver Mo.No. (10 digits)
        var driverName = ""
        var driverMobile = ""
        val driverIdx = rowStrings.indexOfFirst {
            it.contains("Driver", ignoreCase = true) &&
                !it.contains("Signature", ignoreCase = true) &&
                !it.contains("Sign", ignoreCase = true)
        }
        if (driverIdx != -1) {
            val driverRow = rowStrings[driverIdx]
            driverMobile = extractTenDigitMobile(driverRow)
            if (driverMobile.isBlank() && driverIdx + 1 < rowStrings.size) {
                driverMobile = extractTenDigitMobile(rowStrings[driverIdx + 1])
            }

            var namePart = driverRow.replace(
                Regex("(?i)^.*?Driver(?:'s)?\\s*(?:Name)?\\s*[:\\-|]*\\s*"),
                ""
            )
            namePart = namePart.replace(Regex("(?i)\\|?\\s*(?:Driver\\s*)?(?:Contact|Mobile|Mo\\.?\\s*No\\.?|Phone|License|Licence).*"), "")
            namePart = namePart.replace(Regex("(?:\\+?91[\\s\\-]?)?[6-9]\\d{4}[\\s\\-]?\\d{5}"), "")
            namePart = namePart.replace(Regex("\\b\\d{10}\\b"), "")
            driverName = namePart.split("|").firstOrNull()?.trim()?.trimEnd('-', ':', ',') ?: ""
        }

        if (driverMobile.isBlank()) {
            val mobRow = rowStrings.firstOrNull {
                it.contains("Driver", ignoreCase = true) &&
                    (it.contains("Mob", ignoreCase = true) ||
                        it.contains("Contact", ignoreCase = true) ||
                        it.contains("Phone", ignoreCase = true) ||
                        it.contains("No", ignoreCase = true))
            }
            if (mobRow != null) {
                driverMobile = extractTenDigitMobile(mobRow)
            }
        }

        // 11. Remarks
        var remarks = ""
        val remIdx = rowStrings.indexOfFirst {
            it.contains("Remarks", ignoreCase = true) &&
                !it.contains("In Principal Approval", ignoreCase = true)
        }
        if (remIdx != -1) {
            var extracted = rowStrings[remIdx].replace(Regex("(?i)^.*?Remarks\\s*[:\\-|]*\\s*"), "")
            extracted = extracted.replace(Regex("(?i)\\|?\\s*No\\s*of\\s*bags.*"), "")
            remarks = extracted.replace("|", " ").trim()
        }

        return ParsedManifest(
            manifestNo = manifestNo,
            manifestDate = manifestDate,
            senderName = toProperCase(senderName),
            pcbId = pcbId.filter { it.isDigit() },
            vehicleNo = vehicleNo.uppercase(),
            vehicleType = vehicleType,
            wasteCode = wasteCode,
            wasteType = toProperCase(wasteType),
            weightInMt = weightInMt,
            consistency = consistency,
            transporterName = toProperCase(transporterName),
            driverName = toProperCase(driverName),
            driverMobile = driverMobile.filter { it.isDigit() }.takeLast(10),
            remarks = remarks
        )
    }

    private fun extractTenDigitMobile(text: String): String {
        val match = Regex("(?:\\+?91[\\s\\-]?)?([6-9]\\d{4}[\\s\\-]?\\d{5})").find(text)
            ?: Regex("\\b(\\d{10})\\b").find(text)
        val digits = match?.groupValues?.get(1)?.filter { it.isDigit() } ?: ""
        return if (digits.length == 10) digits else ""
    }

    fun normalizeDate(raw: String): String {
        val clean = raw.replace("\\s+".toRegex(), "").replace("/", ".").replace("-", ".")
        val parts = clean.split(".")
        if (parts.size != 3) return clean
        val dd = parts[0].padStart(2, '0')
        val mm = parts[1].padStart(2, '0')
        val yyyy = if (parts[2].length == 2) "20${parts[2]}" else parts[2]
        return "$dd.$mm.$yyyy"
    }

    fun toProperCase(input: String): String {
        return input.trim().replace("\\s+".toRegex(), " ")
            .lowercase()
            .split(" ")
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { it.uppercase() }
            }
    }
}
