import CoreGraphics; import AppKit
// Prints the frontmost app and every on-screen window of the given process IDs. Reads no window contents.
let pids = Set(CommandLine.arguments.dropFirst().compactMap { Int($0) })
print("front:", NSWorkspace.shared.frontmostApplication?.localizedName ?? "?")
let list = CGWindowListCopyWindowInfo([.optionOnScreenOnly], kCGNullWindowID) as! [[String: Any]]
let ours = list.filter { pids.contains($0[kCGWindowOwnerPID as String] as! Int) }
print("on-screen windows of ours:", ours.count)
for w in ours { print(w[kCGWindowBounds as String]!, w[kCGWindowLayer as String]!) }
