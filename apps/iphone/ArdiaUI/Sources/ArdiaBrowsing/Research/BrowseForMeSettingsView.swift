#if canImport(UIKit)
import ArdiaDesign
import ArdiaWeb
import AuthenticationServices
import SwiftUI

struct ContinueWithChatGPTButton: View {
  var onConnected: () -> Void = {}

  @Environment(\.webAuthenticationSession) private var webAuthenticationSession
  @Environment(\.colorScheme) private var colorScheme

  var body: some View {
    let account = BrowseForMe.shared.chatGPT
    Button {
      Task {
        if await account.signIn(using: webAuthenticationSession) { onConnected() }
      }
    } label: {
      HStack(spacing: Spacing.tight) {
        if account.isSigningIn {
          ProgressView()
            .tint(colorScheme == .dark ? .black : .white)
        }
        Text("Continue with ChatGPT", bundle: ArdiaL10n.bundle)
          .font(.body.weight(.semibold))
      }
      .frame(maxWidth: .infinity, minHeight: 48)
      .foregroundStyle(colorScheme == .dark ? Color.black : Color.white)
      .background(colorScheme == .dark ? Color.white : Color.black, in: .rect(cornerRadius: Radius.control, style: .continuous))
      .contentShape(.rect(cornerRadius: Radius.control, style: .continuous))
    }
    .buttonStyle(.ardiaFilled)
    .disabled(account.isSigningIn)
    .accessibilityHint(Text("Signs in with your ChatGPT account so Browse for Me can use your plan", bundle: ArdiaL10n.bundle))
  }
}

struct BrowseForMeSettingsView: View {
  let openLink: (URL) -> Void

  @State private var confirmsDisconnect = false

  private var account: ChatGPTAccount { BrowseForMe.shared.chatGPT }

  var body: some View {
    Form {
      Section {
        Label {
          Text(account.isConnected
            ? ArdiaL10n.text("Answers come from your ChatGPT plan. When it can’t answer, Apple Intelligence writes them on this iPhone.")
            : ArdiaL10n.text("Answers are written on this iPhone by Apple Intelligence. Without it, Browse for Me quotes key lines from the pages, or uses your ChatGPT Plus or Pro plan."))
            .font(.subheadline)
            .foregroundStyle(.secondary)
        } icon: {
          Image(systemName: "sparkle.magnifyingglass")
            .foregroundStyle(.tint)
        }
      }

      if let label = account.accountLabel {
        Section {
          LabeledContent(String(localized: "ChatGPT"), value: label)
          if account.models.count > 1, let model = account.model {
            Picker(ArdiaL10n.text("Model"), selection: Binding(get: { model }, set: { account.choose($0) })) {
              ForEach(account.models) { model in
                Text(model.displayName).tag(model)
              }
            }
            .tint(.secondary)
          } else if let model = account.model {
            LabeledContent(ArdiaL10n.text("Model"), value: model.displayName)
          }
          if let model = account.model, !model.efforts.isEmpty {
            Picker(ArdiaL10n.text("Thinking"), selection: Binding(get: { account.effort ?? "" }, set: { account.chooseEffort($0.isEmpty ? nil : $0) })) {
              Text(model.defaultEffort.map { ArdiaL10n.interpolate("Automatic ({0})", values: [String(describing: ChatGPTEffort.name($0))]) } ?? ArdiaL10n.text("Automatic")).tag("")
              ForEach(model.efforts, id: \.self) { effort in
                Text(ChatGPTEffort.name(effort)).tag(effort)
              }
            }
            .tint(.secondary)
          }
          Button(ArdiaL10n.text("Check Usage")) { openLink(ChatGPTAccount.usageURL) }
          Button(ArdiaL10n.text("Disconnect ChatGPT"), role: .destructive) { confirmsDisconnect = true }
        } footer: {
          Text("Your search and the text of the pages it read go straight from this iPhone to OpenAI on your plan, never through a server of ours. Usage counts toward your ChatGPT limits.", bundle: ArdiaL10n.bundle)
        }
      } else {
        Section {
          ContinueWithChatGPTButton()
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
        } footer: {
          VStack(alignment: .leading, spacing: Spacing.hairline) {
            if let problem = account.problem {
              Text(problem)
                .foregroundStyle(.red)
            }
            Text("Needs ChatGPT Plus or Pro. Your search and the text of the pages it read go straight from this iPhone to OpenAI, never through a server of ours.", bundle: ArdiaL10n.bundle)
          }
          .padding(.top, Spacing.tight)
        }
      }

      if TalkToMe.shared.isSupported {
        TalkToMeSections()
      }
    }
    .navigationTitle(ArdiaL10n.text("Browse for Me"))
    .navigationBarTitleDisplayMode(.inline)
    .onDisappear { account.clearProblem() }
    .confirmationDialog(ArdiaL10n.text("Disconnect ChatGPT?"), isPresented: $confirmsDisconnect, titleVisibility: .visible) {
      Button(ArdiaL10n.text("Disconnect"), role: .destructive) { Task { await account.disconnect() } }
    } message: {
      Text("Browse for Me goes back to answering with Apple Intelligence on this iPhone, where it’s available.", bundle: ArdiaL10n.bundle)
    }
  }
}

struct TalkToMeSections: View {
  @State private var confirmsRemoval = false

  private var talk: TalkToMe { .shared }

  var body: some View {
    Section {
      Toggle(ArdiaL10n.text("Talk to Me"), isOn: Binding(get: { talk.isOn }, set: { talk.isOn = $0 }))
        .accessibilityHint(Text("Reads Browse for Me answers aloud on this iPhone", bundle: ArdiaL10n.bundle))
      if talk.isOn {
        downloadRow
      }
    } footer: {
      Text(TalkToMeCopy.footer(isOn: talk.isOn, download: talk.download))
    }
    .onAppear { talk.refresh() }

    if talk.isOn, talk.isReady {
      Section {
        Picker(ArdiaL10n.text("Speed"), selection: Binding(get: { talk.speed }, set: { talk.speed = $0 })) {
          ForEach(TalkToMe.speeds, id: \.self) { speed in
            Text(Self.speedLabel(speed)).tag(speed)
          }
        }
        .tint(.secondary)
      }

      Section {
        ForEach(TalkToMe.voices) { voice in
          voiceRow(voice)
        }
      } header: {
        Text("Voice", bundle: ArdiaL10n.bundle)
      } footer: {
        Text("Tap a voice to hear it.", bundle: ArdiaL10n.bundle)
      }

      Section {
        if case .ready(let bytes?) = talk.download {
          LabeledContent(ArdiaL10n.text("Voice Download"), value: TalkToMeCopy.size(bytes))
        }
        Button(ArdiaL10n.text("Remove Voice Download"), role: .destructive) { confirmsRemoval = true }
      }
      .confirmationDialog(ArdiaL10n.text("Remove the Voice Download?"), isPresented: $confirmsRemoval, titleVisibility: .visible) {
        Button(ArdiaL10n.text("Remove"), role: .destructive) { talk.removeDownload() }
      } message: {
        Text("Talk to Me turns off. You can download the voice again any time.", bundle: ArdiaL10n.bundle)
      }
    }
  }

  @ViewBuilder
  private var downloadRow: some View {
    switch talk.download {
    case .checking:
      HStack(spacing: Spacing.small) {
        ProgressView()
        Text("Checking for the voice", bundle: ArdiaL10n.bundle)
          .foregroundStyle(.secondary)
      }
      .accessibilityElement(children: .combine)
    case .absent(let bytes):
      Button(bytes.map { ArdiaL10n.interpolate("Download Voice ({0})", values: [String(describing: TalkToMeCopy.size($0))]) } ?? ArdiaL10n.text("Download Voice")) {
        talk.startDownload()
      }
    case .downloading(let fraction):
      VStack(alignment: .leading, spacing: Spacing.tight) {
        HStack {
          Text("Downloading Voice", bundle: ArdiaL10n.bundle)
          Spacer()
          Text(fraction, format: .percent.precision(.fractionLength(0)))
            .monospacedDigit()
            .foregroundStyle(.secondary)
        }
        ProgressView(value: fraction)
      }
      .accessibilityElement(children: .combine)
      .accessibilityValue(Text(fraction, format: .percent.precision(.fractionLength(0))))
      Button(ArdiaL10n.text("Cancel Download"), role: .cancel) { talk.cancelDownload() }
    case .failed(let problem):
      Text(problem)
        .foregroundStyle(.red)
        .fixedSize(horizontal: false, vertical: true)
      Button(ArdiaL10n.text("Try Again")) { talk.startDownload() }
    case .ready:
      EmptyView()
    }
  }

  private func voiceRow(_ voice: TalkToMe.Voice) -> some View {
    let chosen = talk.voice == voice.id
    return Button {
      talk.sample(voice.id)
    } label: {
      HStack(spacing: Spacing.small) {
        VStack(alignment: .leading, spacing: 2) {
          Text(verbatim: voice.id)
            .foregroundStyle(.primary)
          Text(voice.accent)
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
        Spacer()
        if talk.sampling == voice.id {
          Image(systemName: "speaker.wave.2.fill")
            .symbolEffect(.variableColor.iterative)
            .foregroundStyle(.secondary)
            .accessibilityHidden(true)
        }
        if chosen {
          Image(systemName: "checkmark")
            .font(.body.weight(.semibold))
            .foregroundStyle(.tint)
            .accessibilityHidden(true)
        }
      }
      .contentShape(.rect)
    }
    .tint(.primary)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityHint(Text("Chooses this voice and plays a sample", bundle: ArdiaL10n.bundle))
  }

  static func speedLabel(_ speed: Double) -> String {
    speed.formatted(.number.precision(.fractionLength(0...2))) + "×"
  }
}

enum ChatGPTEffort {
  static func name(_ effort: String) -> String {
    switch effort {
    case "none": ArdiaL10n.text("None")
    case "minimal": ArdiaL10n.text("Minimal")
    case "low": ArdiaL10n.text("Low")
    case "medium": ArdiaL10n.text("Medium")
    case "high": ArdiaL10n.text("High")
    case "xhigh": ArdiaL10n.text("Extra High")
    default: effort.capitalized
    }
  }
}
#endif
