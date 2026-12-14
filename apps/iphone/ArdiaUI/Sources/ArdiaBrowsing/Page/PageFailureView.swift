#if canImport(UIKit)
import ArdiaDesign
import ArdiaWeb
import SwiftUI

struct PageFailureView: View {
  let failure: PageFailure
  let isRetrying: Bool
  let retry: () -> Void
  let visitAnyway: () -> Void

  @State private var showsDetails = false
  @State private var confirmsVisit = false
  @State private var failedRetries = 0

  var body: some View {
    ContentUnavailableView {
      Label(failure.title, systemImage: failure.symbol)
        .symbolEffect(.pulse, options: .repeating, isActive: isRetrying)
        .symbolEffect(.wiggle, value: failedRetries)
    } description: {
      Text(failure.message)
    } actions: {
      Button(action: retry) {
        Text(ArdiaL10n.text("Try Again"))
          .opacity(isRetrying ? 0 : 1)
          .overlay {
            if isRetrying { ProgressView() }
          }
      }
      .buttonStyle(.glass)
      .controlSize(.large)
      .disabled(isRetrying)
      if failure.canVisitAnyway {
        if showsDetails {
          Text(PageFailure.untrustedDetails)
            .font(.footnote)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .transition(.opacity)
          Button(ArdiaL10n.text("Visit Website")) { confirmsVisit = true }
            .buttonStyle(.borderless)
        } else {
          Button(ArdiaL10n.text("Show Details")) {
            withAnimation(Motion.fade) { showsDetails = true }
          }
          .buttonStyle(.borderless)
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color(uiColor: .systemBackground))
    .alert(ArdiaL10n.text("Visit This Website?"), isPresented: $confirmsVisit) {
      Button(ArdiaL10n.text("Cancel"), role: .cancel) {}
      Button(ArdiaL10n.text("Visit Website"), role: .destructive, action: visitAnyway)
    } message: {
      Text(ArdiaL10n.text("Its connection isn’t private, so information you send or see there could be read or changed by others."))
    }
    .onChange(of: failure) { showsDetails = false }
    .onChange(of: isRetrying) { was, now in
      if was, !now { failedRetries += 1 }
    }
  }
}

#Preview("Certificate") {
  PageFailureView(
    failure: PageFailure.from(domain: NSURLErrorDomain, code: NSURLErrorServerCertificateHasBadDate, failingURL: URL(string: "https://expired.badssl.com/"), hasCertificate: true)
      ?? .crashed,
    isRetrying: false, retry: {}, visitAnyway: {}
  )
}

#Preview("Offline") {
  PageFailureView(
    failure: PageFailure.from(domain: NSURLErrorDomain, code: NSURLErrorNotConnectedToInternet, failingURL: nil, hasCertificate: false) ?? .crashed,
    isRetrying: true, retry: {}, visitAnyway: {}
  )
}
#endif
