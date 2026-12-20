import Foundation
let options = CommandLine.arguments.dropFirst(3)
var config=Frame()
if options.contains("--cover"){ config.h=1440;config.cover=true }
config.versions = !options.contains("--no-versions")
let cam=try Camera(config)
if config.cover {try cam.still(1.2,"跨年杯-封面.png")}
for time in options.compactMap({Float($0)}) {
    try cam.still(time,"preview/"+String(format:"%05.2f",Double(time))+".png")
}
if options.contains("--movie"){ try cam.export() }
if options.contains("--check"){try inspect(config.versions ? "跨年杯-3D操作" : "跨年杯-小红书")}
