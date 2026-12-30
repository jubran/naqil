package com.jubran.naqil

import java.util.Locale

/** Numbers and names keep their own direction inside Arabic text. */
private fun ltr(text: String) = "\u2066$text\u2069"
fun isolated(text: String) = "\u2068$text\u2069"

fun sizeText(bytes: Long): String {
    if (bytes < 1000) return ltr("$bytes B")
    var value = bytes / 1000.0
    var unit = 0
    val units = listOf("KB", "MB", "GB", "TB")
    while (value >= 999.95 && unit < units.lastIndex) { value /= 1000; unit++ }
    return ltr(String.format(Locale.US, if (value < 100 && unit > 0) "%.1f %s" else "%.0f %s", value, units[unit]))
}

fun filesText(count: Int): String = when {
    count == 1 -> "ملف واحد"
    count == 2 -> "ملفين"
    count % 100 in 3..10 -> "$count ملفات"
    else -> "$count ملف"
}

fun openText(file: SavedFile) = if (file.isApp) "تثبيت" else "فتح"

fun timeLeftText(transfer: Transfer): String? {
    if (transfer.bytesPerSecond <= 0) return null
    val seconds = (transfer.total - transfer.bytes) / transfer.bytesPerSecond
    return when {
        seconds < 60 -> "أقل من دقيقة"
        seconds < 3600 -> "باقي ${seconds / 60 + 1} د"
        else -> "باقي ${seconds / 3600} س ${seconds % 3600 / 60} د"
    }
}

fun titleOf(transfer: Transfer): String {
    val peer = isolated(transfer.peer.ifEmpty { "جهاز" })
    return when (transfer.phase) {
        Phase.PREPARING -> "تجهيز الملفات"
        Phase.CONNECTING -> "الاتصال بـ $peer"
        Phase.WAITING -> "بانتظار موافقة $peer"
        Phase.ASKING -> "$peer يبغى يرسل لك ${filesText(transfer.names.size)}"
        Phase.MOVING -> if (transfer.sending) "إرسال إلى $peer" else "استلام من $peer"
        Phase.DONE -> if (transfer.sending) "وصلت الملفات إلى $peer" else "استلمت ${filesText(transfer.names.size)}"
        Phase.FAILED -> when (transfer.problem) {
            Problem.UNREACHABLE -> "تعذر الاتصال. تأكد أن ناقل مفتوح على الجهاز الثاني ونفس الشبكة"
            Problem.UNREADABLE -> "تعذر فتح الملفات. اخترها مرة ثانية"
            Problem.INCOMPATIBLE -> "حدّث ناقل على الجهازين ثم أعد المحاولة"
            Problem.TAMPERED -> "توقف النقل لأن الاتصال غير آمن"
            Problem.REJECTED -> "$peer رفض الاستلام"
            Problem.BUSY -> "$peer مشغول بنقل ثاني"
            Problem.CANCELLED -> "ألغى $peer النقل"
            Problem.FILE_CHANGED -> "تغيّر ملف أو انحذف أثناء الإرسال"
            Problem.NOT_SAVED -> "تعذر حفظ الملفات. تأكد من المساحة"
            Problem.TIMEOUT -> "ما وصل رد من $peer"
            Problem.LOST, null -> "انقطع الاتصال مع $peer"
        }
    }
}
