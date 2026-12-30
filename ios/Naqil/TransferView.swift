import SwiftUI

/// Covers the screen while files move. The other person sees the same thing.
struct TransferView: View {
    @Environment(AppModel.self) private var model
    let transfer: Transfer
    let open: (URL) -> Void

    var body: some View {
        VStack(spacing: 16) {
            ViewThatFits(in: .vertical) {
                content.frame(maxHeight: .infinity)
                ScrollView { content }
            }
            buttons
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color("Backdrop").ignoresSafeArea())
        .sensoryFeedback(.success, trigger: transfer.phase) { _, new in new == .done }
        .accessibilityAddTraits(.isModal)
    }

    private var content: some View {
        VStack(spacing: 24) {
            switch transfer.phase {
            case .preparing, .connecting: ProgressView().controlSize(.extraLarge)
            case .waiting, .asking: EmptyView()
            case .moving: ring
            case .done: Image(systemName: "checkmark.circle.fill").font(.system(size: 88)).foregroundStyle(Color.accentColor)
            case .failed: Image(systemName: "exclamationmark.circle").font(.system(size: 88)).foregroundStyle(Color.red)
            }
            Text(transfer.title).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
            switch transfer.phase {
            case .waiting, .asking:
                code
                files
            case .moving: details
            case .done where transfer.saved.count > 1, .failed where !transfer.saved.isEmpty: arrived
            default: EmptyView()
            }
        }
        .frame(maxWidth: 520)
    }

    private var code: some View {
        VStack(spacing: 10) {
            Text("تأكد أن الرمز نفسه على الجهازين").foregroundStyle(Color.secondary)
            Text(transfer.code.prefix(3) + " " + transfer.code.suffix(3))
                .font(.system(size: 46, weight: .bold, design: .rounded))
                .monospacedDigit()
                .kerning(3)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .environment(\.layoutDirection, .leftToRight)
                .foregroundStyle(Color("OnPeer"))
                .padding(.horizontal, 28)
                .padding(.vertical, 14)
                .background(Color("Peer"), in: .rect(cornerRadius: 24))
                .accessibilityLabel(transfer.code.map(String.init).joined(separator: " "))
        }
    }

    private var files: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(transfer.names.prefix(4).enumerated()), id: \.offset) { _, name in
                Text(name).lineLimit(1).truncationMode(.middle)
            }
            Group {
                if transfer.names.count > 4 {
                    Text("و\(filesText(transfer.names.count - 4)) غيرها، \(sizeText(transfer.total))")
                } else {
                    Text(sizeText(transfer.total))
                }
            }
            .font(.subheadline)
            .foregroundStyle(Color.secondary)
            if !transfer.fits { Text("المساحة ما تكفي").fontWeight(.semibold).foregroundStyle(Color.red) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .background(Color("Card"), in: .rect(cornerRadius: 20))
    }

    private var arrived: some View {
        VStack(spacing: 0) {
            ForEach(transfer.saved, id: \.self) { url in
                Button { open(url) } label: {
                    HStack(spacing: 12) {
                        Text(url.lastPathComponent).foregroundStyle(Color.primary).lineLimit(1).truncationMode(.middle)
                        Spacer(minLength: 0)
                        Text("فتح").font(.subheadline.weight(.semibold))
                    }
                    .frame(minHeight: 48)
                    .contentShape(.rect)
                }
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
        .background(Color("Card"), in: .rect(cornerRadius: 20))
    }

    private var ring: some View {
        ZStack {
            Circle().stroke(Color.accentColor.opacity(0.16), lineWidth: 12)
            Circle()
                .trim(from: 0, to: transfer.fraction)
                .stroke(Color.accentColor, style: StrokeStyle(lineWidth: 12, lineCap: .round))
                .rotationEffect(.degrees(-90))
            Text("\u{2066}\(Int(transfer.fraction * 100))%\u{2069}")
                .font(.system(size: 44, weight: .bold, design: .rounded))
                .monospacedDigit()
        }
        .frame(width: 200, height: 200)
        .accessibilityElement(children: .combine)
    }

    private var details: some View {
        VStack(spacing: 6) {
            if transfer.names.indices.contains(transfer.fileIndex) {
                Text(transfer.names[transfer.fileIndex]).lineLimit(1).truncationMode(.middle)
            }
            Text(amount).font(.subheadline).foregroundStyle(Color.secondary)
            Text(pace).font(.subheadline).foregroundStyle(Color.secondary)
        }
        .monospacedDigit()
    }

    private var amount: String {
        let bytes = "\(sizeText(transfer.bytes)) من \(sizeText(transfer.total))"
        return transfer.names.count > 1 ? "\(transfer.fileIndex + 1) من \(transfer.names.count)، \(bytes)" : bytes
    }

    private var pace: String {
        guard transfer.bytesPerSecond > 0 else { return " " }
        return [sizeText(transfer.bytesPerSecond) + " في الثانية", transfer.timeLeftText].compactMap { $0 }.joined(separator: "، ")
    }

    @ViewBuilder
    private var buttons: some View {
        HStack(spacing: 12) {
            if transfer.phase == .asking {
                filled("قبول") { model.accept() }.disabled(!transfer.fits)
                outlined("رفض") { model.reject() }
            } else if transfer.phase == .done, transfer.saved.count == 1 {
                filled("فتح") { open(transfer.saved[0]) }
                outlined("تم") { model.dismiss() }
            } else if transfer.isOver {
                filled("تم") { model.dismiss() }
            } else {
                outlined("إلغاء") { model.cancel() }
            }
        }
        .controlSize(.large)
        .frame(maxWidth: 520)
    }

    private func filled(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(title).fontWeight(.semibold).foregroundStyle(Color("OnAccent")).frame(maxWidth: .infinity) }
            .buttonStyle(.borderedProminent)
    }

    private func outlined(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Text(title).frame(maxWidth: .infinity) }
            .buttonStyle(.bordered)
    }
}
