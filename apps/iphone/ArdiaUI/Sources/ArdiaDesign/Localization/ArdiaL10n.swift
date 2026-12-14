import Foundation

public nonisolated enum ArdiaL10n {
  public static var bundle: Bundle { .module }

  public static func text(_ key: String) -> String {
    bundle.localizedString(forKey: key, value: key, table: nil)
  }

  public static func interpolate(_ key: String, values: [String]) -> String {
    render(text(key), values: values)
  }

  static func render(_ template: String, values: [String]) -> String {
    var remaining = template[...]
    var rendered = ""
    while let open = remaining.firstIndex(of: "{") {
      rendered.append(contentsOf: remaining[..<open])
      let tail = remaining[remaining.index(after: open)...]
      if let close = tail.firstIndex(of: "}"),
        let index = Int(tail[..<close]), values.indices.contains(index)
      {
        rendered += values[index]
        remaining = tail[tail.index(after: close)...]
      } else {
        rendered += "{"
        remaining = tail
      }
    }
    rendered.append(contentsOf: remaining)
    return rendered
  }
}
