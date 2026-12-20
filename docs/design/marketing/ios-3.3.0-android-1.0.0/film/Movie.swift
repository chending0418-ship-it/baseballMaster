import AVFoundation
import CoreVideo
import Metal
import Foundation

enum FilmError:Error {
    case missing(String)
}
func check(_ success:Bool,_ step:String,_ err:Error?=nil)throws{
    if !success {throw err ?? FilmError.missing(step)}
}
extension Camera {
    func export()throws {
        let video=folder.appendingPathComponent(config.movieTitle.map { $0 + ".mp4" } ?? (config.versions ? "跨年杯-3D操作.mp4" : "跨年杯-小红书.mp4"))
        let temp=folder.appendingPathComponent("work/encoding-\(UUID().uuidString).mp4")
        let writer=try AVAssetWriter(outputURL:temp,fileType:.mp4)
        writer.shouldOptimizeForNetworkUse=true
        let frameRate:Int32=30
        let frameCount=960
        let end=CMTime(value:Int64(frameCount),timescale:frameRate)
        let settings:[String:Any]=[
            AVVideoCodecKey:AVVideoCodecType.h264,
            AVVideoWidthKey:config.w,AVVideoHeightKey:config.h,
            AVVideoColorPropertiesKey:[AVVideoColorPrimariesKey:AVVideoColorPrimaries_ITU_R_709_2,
                                       AVVideoTransferFunctionKey:AVVideoTransferFunction_ITU_R_709_2,
                                       AVVideoYCbCrMatrixKey:AVVideoYCbCrMatrix_ITU_R_709_2],
            AVVideoCompressionPropertiesKey:[AVVideoAverageBitRateKey:15_500_000,
                                             AVVideoMaxKeyFrameIntervalKey:30,
                                             AVVideoExpectedSourceFrameRateKey:Int(frameRate),
                                             AVVideoProfileLevelKey:AVVideoProfileLevelH264HighAutoLevel,
                                             AVVideoAllowFrameReorderingKey:false]
        ]
        let picture=AVAssetWriterInput(mediaType:.video,outputSettings:settings)
        picture.expectsMediaDataInRealTime=false
        let attributes:[String:Any]=[
            kCVPixelBufferWidthKey as String:config.w,kCVPixelBufferHeightKey as String:config.h,
            kCVPixelBufferMetalCompatibilityKey as String:true,
            kCVPixelBufferPixelFormatTypeKey as String:kCVPixelFormatType_32BGRA,
            kCVPixelBufferIOSurfacePropertiesKey as String:[String:Any]()
        ]
        let frames=AVAssetWriterInputPixelBufferAdaptor(assetWriterInput:picture,sourcePixelBufferAttributes:attributes)
        try check(writer.canAdd(picture),"Cannot encode H.264")
        writer.add(picture)
        let music=AVURLAsset(url:folder.appendingPathComponent("score.wav"))
        guard let track=music.tracks(withMediaType:.audio).first else { throw FilmError.missing("PCM score") }
        let reader=try AVAssetReader(asset:music)
        let samples=AVAssetReaderTrackOutput(track:track,outputSettings:nil)
        reader.add(samples)
        let audio=AVAssetWriterInput(mediaType:.audio,outputSettings:[
            AVFormatIDKey:kAudioFormatMPEG4AAC,AVSampleRateKey:48000,AVNumberOfChannelsKey:2,AVEncoderBitRateKey:256_000
        ])
        audio.expectsMediaDataInRealTime=false
        try check(writer.canAdd(audio),"Cannot encode AAC")
        writer.add(audio)
        var cache:CVMetalTextureCache?
        try check(CVMetalTextureCacheCreate(nil,nil,dev,nil,&cache)==kCVReturnSuccess,"Texture cache")
        try check(writer.startWriting(),"startWriting",writer.error)
        writer.startSession(atSourceTime:.zero)
        try check(reader.startReading(),"startReading",reader.error)
        guard let pool=frames.pixelBufferPool,let targetCache=cache else{throw FilmError.missing("Missing pool")}
        var n=0
        var hasAudio=true
        var lastProgress=Date()
        while n<frameCount || hasAudio {
            while FileManager.default.fileExists(atPath:folder.appendingPathComponent("pause").path) {
                Thread.sleep(forTimeInterval:0.25)
                lastProgress=Date()
            }
            var work=false
            try autoreleasepool{
                if n<frameCount && picture.isReadyForMoreMediaData {
                    var pix:CVPixelBuffer?
                    try check(CVPixelBufferPoolCreatePixelBuffer(nil,pool,&pix)==kCVReturnSuccess,"Missing frame")
                    var reference:CVMetalTexture?
                    try check(CVMetalTextureCacheCreateTextureFromImage(nil,targetCache,pix!,nil,
                        .bgra8Unorm,config.w,config.h,0,&reference)==kCVReturnSuccess,"Metal pixel view")
                    let valid=reference!
                    let texture=CVMetalTextureGetTexture(valid)!
                    let seconds=Float(n)/Float(frameRate)
                    try withExtendedLifetime(valid){try render(seconds,texture)}
                    try check(frames.append(pix!,withPresentationTime:CMTime(value:Int64(n),timescale:frameRate)),
                              "Failed to write frame",writer.error)
                    n+=1
                    work=true
                    if n%120==0 {print("\(video.lastPathComponent) \(n)/\(frameCount)");fflush(stdout)}
                    if n==frameCount {picture.markAsFinished()}
                }
                if hasAudio && audio.isReadyForMoreMediaData {
                    if let buffer=samples.copyNextSampleBuffer() {
                        try check(audio.append(buffer),"Failed to write AAC",writer.error)
                    } else {
                        try check(reader.status == .completed,"Unexpected end of score",reader.error)
                        hasAudio=false
                        audio.markAsFinished()
                    }
                    work=true
                }
            }
            if work { lastProgress=Date() }
            else {
                try check(writer.status == .writing && Date().timeIntervalSince(lastProgress)<40,"Encoder stall",writer.error)
                Thread.sleep(forTimeInterval:0.002)
            }
        }
        writer.endSession(atSourceTime:end)
        let done=DispatchSemaphore(value:0)
        writer.finishWriting{ done.signal() }
        done.wait()
        try check(writer.status == .completed,"Video export failed",writer.error)
        if FileManager.default.fileExists(atPath:video.path) {
            _=try FileManager.default.replaceItemAt(video,withItemAt:temp)
        } else {try FileManager.default.moveItem(at:temp,to:video)}
    }
}
