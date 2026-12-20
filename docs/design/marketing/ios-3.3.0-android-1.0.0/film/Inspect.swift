import AVFoundation
import AppKit
import CoreMedia
import CoreVideo
import Foundation
import CryptoKit

func inspect(_ name:String)throws{
    let url=folder.appendingPathComponent(name+".mp4")
    let movie=AVURLAsset(url:url)
    guard let video=movie.tracks(withMediaType:.video).first, let audio=movie.tracks(withMediaType:.audio).first else {
        throw FilmError.missing("Missing tracks")
    }
    try check(movie.tracks.count==2 && abs(movie.duration.seconds-32)<0.005,"Unexpected track layout")
    try check(video.naturalSize==CGSize(width:1080,height:1920),"Unexpected canvas")
    try check(video.nominalFrameRate==30 && abs(video.timeRange.duration.seconds-32)<0.005,"Track duration or cadence")
    let vformat=video.formatDescriptions.first! as! CMFormatDescription
    let aformat=audio.formatDescriptions.first! as! CMFormatDescription
    try check(CMFormatDescriptionGetMediaSubType(vformat)==kCMVideoCodecType_H264,"Expected AVC")
    try check(CMFormatDescriptionGetMediaSubType(aformat)==kAudioFormatMPEG4AAC,"Expected AAC")
    let asbd=CMAudioFormatDescriptionGetStreamBasicDescription(aformat)!.pointee
    try check(asbd.mSampleRate==48000 && asbd.mChannelsPerFrame==2,"Unexpected AAC format")
    let reader=try AVAssetReader(asset:movie)
    let pic=AVAssetReaderTrackOutput(track:video,outputSettings:[
        kCVPixelBufferPixelFormatTypeKey as String:kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange])
    let pcm=AVAssetReaderTrackOutput(track:audio,outputSettings:[
        AVFormatIDKey:kAudioFormatLinearPCM,AVLinearPCMBitDepthKey:32,AVLinearPCMIsFloatKey:true,
        AVLinearPCMIsBigEndianKey:false, AVLinearPCMIsNonInterleaved:false])
    reader.add(pic);reader.add(pcm)
    try check(reader.startReading(),"Decoder unavailable")
    var n=0,styles=[Double](), levels=[Double](), peak:Float=0
    while let sample=pic.copyNextSampleBuffer() {
        let t=CMSampleBufferGetPresentationTimeStamp(sample).seconds
        try check(abs(t-Double(n)/30)<0.0002,"Missing frame \(n)")
        guard let p=CMSampleBufferGetImageBuffer(sample) else {throw FilmError.missing("Invalid frame")}
        CVPixelBufferLockBaseAddress(p,.readOnly)
        let row=CVPixelBufferGetBytesPerRowOfPlane(p,0)
        let plane=CVPixelBufferGetBaseAddressOfPlane(p,0)!.assumingMemoryBound(to:UInt8.self)
        var dark=Int.max, light=0, total=0, count=0
        for y in stride(from:10,to:1920,by:23) {
            for x in stride(from:10,to:1080,by:23) {
                let v=Int(plane[y*row+x])
                dark=min(v,dark);light=max(light,v);total+=v;count+=1
            }
        }
        CVPixelBufferUnlockBaseAddress(p,.readOnly)
        try check(light-dark>90,"Blank frame \(n)")
        styles.append(Double(total)/Double(count))
        n+=1
    }
    var samples=0
    while let sample=pcm.copyNextSampleBuffer() {
        let count=CMSampleBufferGetNumSamples(sample)*2
        guard let buf=CMSampleBufferGetDataBuffer(sample) else {throw FilmError.missing("Bad PCM data")}
        var array=Array(repeating:Float(0),count:count)
        try check(CMBlockBufferCopyDataBytes(buf,atOffset:0,dataLength:count*4,destination:&array)==noErr,"Empty PCM")
        var power:Double=0
        for v in array {peak=max(peak,abs(v));power+=Double(v*v)}
        levels.append(power)
        samples+=count
    }
    try check(reader.status == .completed && n==960,"Unexpected end",reader.error)
    try check(abs(Double(samples)/96000 - 32)<0.025 && peak<1 && peak>0.15,"Audio level or duration")
    let cuts:[Double]=[0.0,1.63,3.01,4.85,5.58,6.67,8.51,9.6,10.7,12.39,13.35,14.2,15.44,16.93,
                       18.13,19.55,21.71,22.33,23.11,24.77,25.91,27.02,28.95,30.3,31.96]
    let actual=folder.appendingPathComponent(name+"-抽帧",isDirectory:true)
    try FileManager.default.createDirectory(at:actual,withIntermediateDirectories:true)
    let image=AVAssetImageGenerator(asset:movie)
    image.requestedTimeToleranceBefore = .zero
    image.requestedTimeToleranceAfter = .zero
    for time in cuts {
        let frame=Int64((time*30).rounded(.down))
        let still=try image.copyCGImage(at:CMTime(value:frame,timescale:30),actualTime:nil)
        let png=NSBitmapImageRep(cgImage:still).representation(using:.png,properties:[:])!
        try png.write(to:actual.appendingPathComponent(String(format:"%05.2f",time)+".png"))
    }
    let sha=SHA256.hash(data:try Data(contentsOf:url,options:.mappedIfSafe)).map{String(format:"%02x",$0)}.joined()
    let stats:[String:Any]=[
        "filename":url.lastPathComponent,"sha256":sha,"duration":movie.duration.seconds,
        "video":"H.264","frameRate":video.nominalFrameRate,"width":1080,"height":1920,
        "videoMbps":Double(video.estimatedDataRate)/1_000_000,"decodedFrames":n,"allTimestampsInOrder":true,
        "rangeOfFrameMeans":[styles.min()!,styles.max()!],"audio":"AAC stereo 48 kHz","decodedStereoSamples":samples/2,
        "decodedPeakDbFS":20*log10(peak),"decodedRMSDbFS":10*log10(levels.reduce(0,+)/Double(samples)),
        "audioKbps":Double(audio.estimatedDataRate)/1000,"labelsInSeconds":cuts, "selectedFrameNumbers": cuts.map{Int(($0*30).rounded(.down))}]
    let data=try JSONSerialization.data(withJSONObject:stats,options:[.prettyPrinted,.sortedKeys])
    print(String(decoding:data,as:UTF8.self))
    try data.write(to:folder.appendingPathComponent(name+"-检查.json"))
}
