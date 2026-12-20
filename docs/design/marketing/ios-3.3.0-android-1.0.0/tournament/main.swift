import Foundation
let args=CommandLine.arguments.dropFirst(3)
var config=Frame()
config.cover=args.contains("--cover")
if config.cover {config.h=1440}
config.customBackdrop=true
config.customShutter=[0...1.42,3.06...6.04,7.33...8.11,9.46...10.14,14.69...15.48,15.7...16.85,18.45...19.22,20.02...21.18,22.33...23.11,24.72...25.36,27.09...27.95,29.43...30.25]
config.versions = !args.contains("--xhs")
let name=config.versions ? "三场一届-微信视频号":"三场一届-小红书"
config.movieTitle=name
let c=try Camera(config)
let prefix=config.versions ? "w":"x"
if config.cover{try c.still(1.6,"preview/封面主视觉.png")}
for time in args.compactMap({Float($0)}) {
    try c.still(time,"preview/"+prefix+String(format:"%05.2f",Double(time))+".png")
}
if args.contains("--movie"){try c.export()}
if args.contains("--check"){try inspect(name)}
