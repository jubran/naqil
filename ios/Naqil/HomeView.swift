import Network
import PhotosUI
import QuickLook
import SwiftUI

/// Where the picked files go.
private struct Target {
    let name: String
    let endpoint: NWEndpoint
}

struct HomeView: View {
    @Environment(AppModel.self) private var model

    @State private var target: Target?
    @State private var isChoosingSource = false
    @State private var isPickingPhotos = false
    @State private var isPickingFiles = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var isRenaming = false
    @State private var newName = ""
    @State private var isTypingAddress = false
    @State private var typedAddress = ""
    @State private var isAddressWrong = false
    @State private var preview: URL?
    @State private var deleting: SavedFile?
    @State private var photosResult: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    deviceRow
                    if !model.shared.isEmpty { sharedRow }
                }
                Section("الأجهزة القريبة") {
                    if model.nearby.isDenied {
                        Button("اسمح لناقل بالوصول إلى الشبكة المحلية") { openSettings() }
                            .listRowBackground(Color("Card"))
                    } else if model.nearby.peers.isEmpty {
                        SearchingView()
                    }
                    ForEach(model.nearby.peers) { peer in
                        PeerRow(peer: peer) { choose(Target(name: peer.name.name, endpoint: peer.endpoint)) }
                    }
                    Button("اتصال بعنوان الجهاز") {
                        typedAddress = ""
                        isTypingAddress = true
                    }
                    .listRowBackground(Color("Card"))
                }
                if !model.received.isEmpty {
                    Section("المستلمة") {
                        ForEach(model.received) { file in receivedRow(file) }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(Color("Backdrop"))
            .navigationTitle("ناقل")
        }
        .confirmationDialog(target.map { "إرسال إلى \(isolated($0.name))" } ?? "", isPresented: $isChoosingSource, titleVisibility: .visible) {
            Button("صور وفيديو") { isPickingPhotos = true }
            Button("ملفات") { isPickingFiles = true }
            Button("إلغاء", role: .cancel) {}
        }
        // The originals are sent as they are, without converting.
        .photosPicker(isPresented: $isPickingPhotos, selection: $photos, maxSelectionCount: 100, matching: .any(of: [.images, .videos]), preferredItemEncoding: .current)
        .onChange(of: photos) { _, items in
            guard !items.isEmpty, let target else { return }
            photos = []
            model.send(to: target.endpoint, named: target.name) { await Outbox.add(items) }
        }
        .fileImporter(isPresented: $isPickingFiles, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            guard case .success(let urls) = result, !urls.isEmpty, let target else { return }
            model.send(to: target.endpoint, named: target.name) { await Outbox.add(urls) }
        }
        .alert("اسم هذا الجهاز", isPresented: $isRenaming) {
            TextField("الاسم", text: $newName)
            Button("حفظ") { model.rename(newName) }
            Button("إلغاء", role: .cancel) {}
        }
        .alert("عنوان الجهاز الثاني", isPresented: $isTypingAddress) {
            TextField("192.168.1.5", text: $typedAddress).keyboardType(.numbersAndPunctuation)
            Button("متابعة") { useTypedAddress() }
            Button("إلغاء", role: .cancel) {}
        }
        .alert("العنوان غير صحيح", isPresented: $isAddressWrong) { Button("حسنًا", role: .cancel) {} }
        .alert(photosResult ?? "", isPresented: Binding { photosResult != nil } set: { if !$0 { photosResult = nil } }) {
            Button("حسنًا", role: .cancel) {}
        }
        .alert("حذف \(isolated(deleting?.name ?? ""))؟", isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } }, presenting: deleting) { file in
            Button("حذف", role: .destructive) { model.delete(file) }
            Button("إلغاء", role: .cancel) {}
        }
        .quickLookPreview($preview)
        .overlay {
            if let transfer = model.transfer { TransferView(transfer: transfer) { preview = $0 } }
        }
    }

    private var deviceRow: some View {
        Button {
            newName = model.deviceName
            isRenaming = true
        } label: {
            HStack(spacing: 14) {
                Badge(symbol: "iphone", isPeer: false)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.deviceName).font(.headline).foregroundStyle(Color.primary).lineLimit(1)
                    if let address = model.nearby.address {
                        Text(isolated(address)).font(.subheadline).foregroundStyle(Color.secondary)
                    }
                }
                Spacer()
                Image(systemName: "pencil")
            }
        }
        .accessibilityHint("تغيير الاسم")
        .listRowBackground(Color("Card"))
    }

    private var sharedRow: some View {
        HStack {
            Text("اختر الجهاز لإرسال \(filesText(model.shared.count))").font(.subheadline.weight(.semibold))
            Spacer()
            Button("إلغاء", systemImage: "xmark") { model.dropShared() }
                .labelStyle(.iconOnly)
                .buttonStyle(.borderless)
        }
        .foregroundStyle(Color("OnPeer"))
        .listRowBackground(Color("Peer"))
    }

    private func receivedRow(_ file: SavedFile) -> some View {
        Button { preview = file.url } label: {
            HStack(spacing: 14) {
                Badge(symbol: symbol(for: file), isPeer: false)
                VStack(alignment: .leading, spacing: 2) {
                    Text(file.name).foregroundStyle(Color.primary).lineLimit(1).truncationMode(.middle)
                    Text(sizeText(file.size)).font(.subheadline).foregroundStyle(Color.secondary)
                }
                Spacer(minLength: 0)
                Menu {
                    if file.isMedia {
                        Button("حفظ في الصور", systemImage: "photo.badge.plus") { save(file) }
                    }
                    ShareLink(item: file.url) { Label("مشاركة", systemImage: "square.and.arrow.up") }
                    Button("حذف", systemImage: "trash", role: .destructive) { deleting = file }
                } label: {
                    Image(systemName: "ellipsis").frame(width: 44, height: 44)
                }
                .accessibilityLabel("خيارات \(file.name)")
            }
        }
        .listRowBackground(Color("Card"))
    }

    private func symbol(for file: SavedFile) -> String {
        if file.type.conforms(to: .image) { return "photo" }
        if file.type.conforms(to: .movie) { return "film" }
        if file.type.conforms(to: .audio) { return "waveform" }
        return "doc"
    }

    private func save(_ file: SavedFile) {
        Task { photosResult = await model.saveToPhotos(file) ? "انحفظ في الصور" : "تعذر الحفظ في الصور" }
    }

    private func choose(_ target: Target) {
        if model.shared.isEmpty {
            self.target = target
            isChoosingSource = true
        } else {
            model.sendShared(to: target.endpoint, named: target.name)
        }
    }

    private func useTypedAddress() {
        let address = typedAddress.trimmingCharacters(in: .whitespaces)
        // The next panel can open only after this one has closed.
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            if let endpoint = Nearby.endpoint(address: address) {
                choose(Target(name: address, endpoint: endpoint))
            } else {
                isAddressWrong = true
            }
        }
    }

    private func openSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
}

private struct Badge: View {
    let symbol: String
    let isPeer: Bool

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 19, weight: .medium))
            .foregroundStyle(isPeer ? Color("OnPeer") : Color.accentColor)
            .frame(width: 44, height: 44)
            .background(isPeer ? Color("Peer") : Color.accentColor.opacity(0.14), in: .rect(cornerRadius: 14))
            .accessibilityHidden(true)
    }
}

private struct PeerRow: View {
    let peer: Peer
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Badge(symbol: peer.name.platform == "i" ? "iphone" : "candybarphone", isPeer: true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(peer.name.name).font(.headline).foregroundStyle(Color.primary).lineLimit(1)
                    Text(peer.name.platform == "i" ? "آيفون" : "أندرويد").font(.subheadline).foregroundStyle(Color.secondary)
                }
                Spacer()
                Text("إرسال").font(.subheadline.weight(.semibold))
            }
            .padding(.vertical, 4)
        }
        .listRowBackground(Color("Card"))
    }
}

private struct SearchingView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 12) {
            TimelineView(.animation(paused: reduceMotion)) { context in
                let progress = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 2.6) / 2.6
                ZStack {
                    ForEach(0..<3, id: \.self) { index in
                        let step = (progress + Double(index) / 3).truncatingRemainder(dividingBy: 1)
                        Circle()
                            .stroke(Color.accentColor.opacity((1 - step) * 0.5), lineWidth: 2)
                            .frame(width: 46 + 104 * step, height: 46 + 104 * step)
                    }
                    Image(systemName: "iphone")
                        .foregroundStyle(Color("OnAccent"))
                        .frame(width: 46, height: 46)
                        .background(Color.accentColor, in: .circle)
                }
            }
            .frame(width: 150, height: 150)
            .accessibilityHidden(true)
            Text("افتح ناقل على الجهاز الثاني")
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
        .listRowBackground(Color("Card"))
    }
}
