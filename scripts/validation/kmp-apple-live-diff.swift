// swift scripts/validation/kmp-apple-live-diff.swift before/screens after/screens [--check-desk]
// Compare the unedited simulator attachments, including clocks and status bars.
import CoreGraphics
import Foundation
import ImageIO

func decode(_ url: URL) -> (width: Int, height: Int, pixels: [UInt32]) {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
          let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
        fatalError("Unreadable screenshot \(url.path)")
    }
    let (width, height) = (image.width, image.height)
    var pixels = [UInt32](repeating: 0, count: width * height)
    pixels.withUnsafeMutableBytes { buffer in
        let context = CGContext(data: buffer.baseAddress, width: width, height: height,
                                bitsPerComponent: 8, bytesPerRow: width * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    }
    return (width, height, pixels)
}

// Inclusive bounds of the running match clock on the two test devices.
let timers = [
    ("phone", 1320, 2868, 1070...1170, 390...430),
    ("pad", 1668, 2420, 525...600, 240...270),
]

func compare(_ old: URL, _ new: URL) -> [String: Any] {
    let a = decode(old), b = decode(new)
    precondition(a.width == b.width && a.height == b.height, "Inconsistent size for \(old.lastPathComponent)")
    var count = 0, maxDelta = 0, x0 = a.width, y0 = a.height, x1 = 0, y1 = 0
    var outsideTimer = 0, maxOutsideTimer = 0
    let clock = timers.first { $0.1 == a.width && $0.2 == a.height }
    a.pixels.withUnsafeBufferPointer { left in
        b.pixels.withUnsafeBufferPointer { right in
            for y in 0..<a.height {
                let row = y * a.width
                if memcmp(left.baseAddress! + row, right.baseAddress! + row, a.width * 4) == 0 { continue }
                y0 = min(y, y0)
                y1 = y
                for x in 0..<a.width where left[row + x] != right[row + x] {
                    count += 1
                    x0 = min(x, x0)
                    x1 = max(x, x1)
                    var difference = 0
                    for shift in [0, 8, 16, 24] {
                        let l = Int((left[row + x] >> shift) & 0xff)
                        let r = Int((right[row + x] >> shift) & 0xff)
                        difference = max(difference, abs(l - r))
                    }
                    maxDelta = max(maxDelta, difference)
                    if let clock, !(clock.3.contains(x) && clock.4.contains(y)) {
                        outsideTimer += 1
                        maxOutsideTimer = max(maxOutsideTimer, difference)
                    }
                }
            }
        }
    }
    var comparison: [String: Any] = ["width": a.width, "height": a.height, "changed": count,
        "maxChannelDelta": maxDelta, "boundsInclusive": count == 0 ? [] : [x0, y0, x1, y1]]
    if clock != nil {
        comparison["changedOutsideTimer"] = outsideTimer
        comparison["maxChannelDeltaOutsideTimer"] = maxOutsideTimer
    }
    return comparison
}

let checkDesk = CommandLine.arguments.last == "--check-desk"
guard CommandLine.arguments.count == (checkDesk ? 4 : 3) else { fatalError("Expected two screenshot directories") }
let folders = CommandLine.arguments.dropFirst().prefix(2).map { URL(fileURLWithPath: $0) }
let names = try folders.map {
    try FileManager.default.contentsOfDirectory(atPath: $0.path).filter { $0.hasSuffix(".png") }.sorted()
}
precondition(!names[0].isEmpty && names[0] == names[1], "Expected matching sets of screenshots")
var report: [String: [String: Any]] = [:]
for name in names[0] {
    report[name] = compare(folders[0].appendingPathComponent(name), folders[1].appendingPathComponent(name))
}
let data = try JSONSerialization.data(withJSONObject: report, options: [.sortedKeys, .prettyPrinted])
print(String(decoding: data, as: UTF8.self))

if checkDesk {
    // These are the timer digits at the native resolutions of the two test
    // devices. Only compare steady scoring states, without a pressed control.
    var failed = false
    for (device, width, height, x, y) in timers {
        for step in ["loaded", "walk", "undo", "redo", "wild", "reopened", "strikeout"] {
            let name = "\(device)-\(step).png"
            guard let item = report[name], item["width"] as? Int == width, item["height"] as? Int == height,
                  let bounds = item["boundsInclusive"] as? [Int] else {
                fatalError("Missing or unexpected screenshot size for \(name)")
            }
            if !bounds.isEmpty && !(x.contains(bounds[0]) && y.contains(bounds[1]) &&
                                   x.contains(bounds[2]) && y.contains(bounds[3])) {
                let message = "Scoring screen changed outside the clock in \(name) at \(bounds)\n"
                FileHandle.standardError.write(Data(message.utf8))
                failed = true
            }
        }
    }
    if failed { exit(1) }
}
