import AVKit
import SwiftUI

@main
struct NuvoraApp: App {
    var body: some Scene {
        WindowGroup {
            PlaybackView()
                .preferredColorScheme(.dark)
        }
    }
}

struct PlaybackView: View {
    @State private var address = ""
    @State private var player: AVPlayer?
    @State private var failure: String?
    @State private var observation: NSKeyValueObservation?

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Nuvora Player").font(.largeTitle.bold())
            TextField("Authorized HTTPS media URL", text: $address)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .onSubmit(play)
            Button("Play", action: play)
                .buttonStyle(.borderedProminent)
            if let failure {
                Text(failure).accessibilityLabel("Playback error. " + failure)
            }
            if let player {
                VideoPlayer(player: player)
            } else {
                Spacer()
            }
        }
        .padding()
        .onDisappear {
            observation?.invalidate()
            player?.pause()
        }
    }

    private func play() {
        guard let url = URL(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme?.lowercased() == "https",
              url.host?.isEmpty == false, url.user == nil, url.password == nil else {
            failure = "Enter an HTTPS address without embedded credentials."
            return
        }
        observation?.invalidate()
        player?.pause()
        failure = nil
        let item = AVPlayerItem(url: url)
        player = AVPlayer(playerItem: item)
        observation = item.observe(\.status, options: [.initial, .new]) { item, _ in
            if item.status == .failed {
                DispatchQueue.main.async {
                    if player?.currentItem === item {
                        failure = "Playback failed. Check stream access and device support."
                    }
                }
            }
        }
        player?.play()
    }
}
