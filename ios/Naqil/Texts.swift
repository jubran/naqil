import Foundation

/// Numbers and names keep their own direction inside Arabic text.
func isolated(_ text: String) -> String { "\u{2068}\(text)\u{2069}" }

func sizeText(_ bytes: Int64) -> String {
    if bytes < 1000 { return "\u{2066}\(bytes) B\u{2069}" }
    let units = ["KB", "MB", "GB", "TB"]
    var value = Double(bytes) / 1000
    var unit = 0
    while value >= 999.95, unit < units.count - 1 {
        value /= 1000
        unit += 1
    }
    let number = String(format: value < 100 && unit > 0 ? "%.1f" : "%.0f", locale: Locale(identifier: "en_US_POSIX"), value)
    return "\u{2066}\(number) \(units[unit])\u{2069}"
}

func filesText(_ count: Int) -> String {
    switch count {
    case 1: "ملف واحد"
    case 2: "ملفين"
    case _ where (3...10).contains(count % 100): "\(count) ملفات"
    default: "\(count) ملف"
    }
}

extension Transfer {
    var fraction: Double { total > 0 ? min(1, Double(bytes) / Double(total)) : 0 }

    var timeLeftText: String? {
        guard bytesPerSecond > 0 else { return nil }
        let seconds = (total - bytes) / bytesPerSecond
        if seconds < 60 { return "أقل من دقيقة" }
        if seconds < 3600 { return "باقي \(seconds / 60 + 1) د" }
        return "باقي \(seconds / 3600) س \(seconds % 3600 / 60) د"
    }

    var title: String {
        let peer = isolated(self.peer.isEmpty ? "جهاز" : self.peer)
        switch phase {
        case .preparing: return "تجهيز الملفات"
        case .connecting: return "الاتصال بـ \(peer)"
        case .waiting: return "بانتظار موافقة \(peer)"
        case .asking: return "\(peer) يبغى يرسل لك \(filesText(names.count))"
        case .moving: return sending ? "إرسال إلى \(peer)" : "استلام من \(peer)"
        case .done: return sending ? "وصلت الملفات إلى \(peer)" : "استلمت \(filesText(names.count))"
        case .failed: break
        }
        switch problem {
        case .unreachable: return "تعذر الاتصال. تأكد أن ناقل مفتوح على الجهاز الثاني ونفس الشبكة"
        case .unreadable: return "تعذر فتح الملفات. اخترها مرة ثانية"
        case .failure(let failure):
            switch failure {
            case .incompatible: return "حدّث ناقل على الجهازين ثم أعد المحاولة"
            case .tampered: return "توقف النقل لأن الاتصال غير آمن"
            case .rejected: return "\(peer) رفض الاستلام"
            case .busy: return "\(peer) مشغول بنقل ثاني"
            case .cancelled, .cancelledByPeer: return "ألغى \(peer) النقل"
            case .fileChanged: return "تغيّر ملف أو انحذف أثناء الإرسال"
            case .noSpace: return "تعذر حفظ الملفات. تأكد من المساحة"
            case .timeout: return "ما وصل رد من \(peer)"
            case .connectionLost: return "انقطع الاتصال مع \(peer)"
            }
        case nil: return "انقطع الاتصال مع \(peer)"
        }
    }
}
