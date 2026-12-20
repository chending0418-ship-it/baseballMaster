import Foundation
import Metal
import MetalKit
import AppKit
import simd
struct Params {
    var model: M4, frame: V4, tint: V4, motion: V4, accent: V4
}
let white=V4(1,1,1,1), blank=V4(0,0,-1,0)
let lime=V4(0.843,0.988,0.376,1)
let graphite=V4(0.38,0.41,0.43,1), rubber=V4(0.05,0.06,0.068,1), chrome=V4(0.79,0.82,0.81,1)
func saturate(_ x:Float)->Float {min(1,max(0,x))}
func smooth(_ v:Float,_ a:Float,_ b:Float)->Float { let x=saturate((v-a)/(b-a));return x*x*(3-2*x) }
func mix(_ a:Float,_ b:Float,_ u:Float) -> Float {a+(b-a)*u}
func focus(_ x:Float,_ y:Float,_ start:Float,_ duration:Float,_ t:Float,_ width:Float=0.088)->V4{
    V4(x,y,(t-start)/duration,width)
}
let folder = URL(fileURLWithPath:CommandLine.arguments[1],isDirectory:true)
let source = URL(fileURLWithPath:CommandLine.arguments[2],isDirectory:true)
struct Frame {
    var w:Int = 1080
    var h:Int = 1920
    var cover:Bool = false
    var versions:Bool = true
    var samples:Int = 4
    var customShutter: [ClosedRange<Float>]?
    var movieTitle: String?
    var customBackdrop = false
}
final class Camera {
    let dev:MTLDevice, queue:MTLCommandQueue, workshop:Workshop
    let config:Frame, width:Float, height:Float
    let pipeline:MTLRenderPipelineState, overlay:MTLRenderPipelineState
    let depth:MTLDepthStencilState, flat:MTLDepthStencilState
    let buffer:MTLTexture, z:MTLTexture, samples:[MTLTexture], shutter:MTLRenderPipelineState
    var encoder:MTLRenderCommandEncoder!
    var textures=[String:MTLTexture]()
    private let renderer:MTKTextureLoader
    private var frame:V4 = .zero
    init(_ config:Frame)throws{
        let dev = MTLCreateSystemDefaultDevice()!
        self.dev=dev;queue=dev.makeCommandQueue()!;workshop=Workshop(dev)
        self.config=config;width=Float(config.w);height=Float(config.h)
        self.renderer=MTKTextureLoader(device:dev)
        let shader=try dev.makeLibrary(source:String(contentsOf:source.appendingPathComponent("Studio.metal"),encoding:.utf8),options:nil)
        let pass=MTLRenderPipelineDescriptor()
        pass.vertexFunction=shader.makeFunction(name:"studioVertex")
        pass.fragmentFunction=shader.makeFunction(name:"studioFragment")
        pass.colorAttachments[0].pixelFormat = .bgra8Unorm
        pass.depthAttachmentPixelFormat = .depth32Float
        pass.rasterSampleCount = config.samples
        pipeline=try dev.makeRenderPipelineState(descriptor:pass)
        let a=pass.colorAttachments[0]!
        a.isBlendingEnabled=true
        a.sourceRGBBlendFactor = .sourceAlpha;a.destinationRGBBlendFactor = .oneMinusSourceAlpha
        a.sourceAlphaBlendFactor = .one;a.destinationAlphaBlendFactor = .oneMinusSourceAlpha
        overlay=try dev.makeRenderPipelineState(descriptor:pass)
        let depthSetup=MTLDepthStencilDescriptor()
        depthSetup.depthCompareFunction = .lessEqual;depthSetup.isDepthWriteEnabled=true
        depth=dev.makeDepthStencilState(descriptor:depthSetup)!
        depthSetup.depthCompareFunction = .always;depthSetup.isDepthWriteEnabled=false
        flat=dev.makeDepthStencilState(descriptor:depthSetup)!
        func tmp(_ pf:MTLPixelFormat) -> MTLTexture {
            let d=MTLTextureDescriptor.texture2DDescriptor(pixelFormat:pf,width:config.w,height:config.h,mipmapped:false)
            d.storageMode = .memoryless;d.usage = .renderTarget
            d.textureType = .type2DMultisample;d.sampleCount=config.samples
            return dev.makeTexture(descriptor:d)!
        }
        buffer=tmp(.bgra8Unorm);z=tmp(.depth32Float)
        let exposure=MTLRenderPipelineDescriptor()
        exposure.vertexFunction=shader.makeFunction(name:"frameCorner")
        exposure.fragmentFunction=shader.makeFunction(name:"shutter")
        exposure.colorAttachments[0].pixelFormat = .bgra8Unorm
        shutter=try dev.makeRenderPipelineState(descriptor:exposure)
        let d=MTLTextureDescriptor.texture2DDescriptor(pixelFormat:.bgra8Unorm,width:config.w,height:config.h,mipmapped:false)
        d.storageMode = .private
        d.usage = [.renderTarget,.shaderRead]
        samples=(0..<5).map{_ in dev.makeTexture(descriptor:d)!}
    }
    func image(_ name:String)->MTLTexture{
        if let item=textures[name]{return item}
        let input=folder.appendingPathComponent("source/\(name).png")
        let tex=try! renderer.newTexture(URL:input, options:[.SRGB:false,.generateMipmaps:true,.origin:MTKTextureLoader.Origin.topLeft])
        textures[name]=tex
        return tex
    }
    func draw(_ model:M4,_ mesh:Geometry,_ surface:Int,_ color:V4=white,_ motion:V4=blank,_ accent:V4=blank,_ tex:String="product"){
        frame.w=Float(surface)
        var params=Params(model:model,frame:frame,tint:color,motion:motion,accent:accent)
        let count=MemoryLayout<Params>.stride
        encoder.setVertexBuffer(mesh.vertices,offset:0,index:0)
        encoder.setVertexBytes(&params,length:count,index:1)
        encoder.setFragmentBytes(&params,length:count,index:0)
        encoder.setFragmentTexture(image(tex),index:0)
        encoder.drawIndexedPrimitives(type:.triangle,indexCount:mesh.count,indexType:.uint32,indexBuffer:mesh.indices,indexBufferOffset:0)
    }
    func quad(_ x:Float,_ y:Float,_ w:Float,_ h:Float,_ angle:Float=0)->M4 {
        tr(x-width/2,height/2-y,0)*rz(angle)*scale(w,h,1)
    }
    func layer(_ name:String,_ x:Float,_ y:Float,_ mag:Float=1,_ alpha:Float=1,_ col:V4=white){
        if alpha<=0{return}
        let art=image(name)
        let m=quad(x,y,Float(art.width)*mag/2,Float(art.height)*mag/2)
        draw(m,workshop.quad(),8,V4(col.x,col.y,col.z,alpha),blank,blank,name)
    }
    func label(_ text:String,_ y:Float,_ t:Float,_ enter:Float,_ exit:Float,_ size:Float=1,_ x:Float=540){
        if t<enter || t>=exit{return}
        let inAmt=smooth(t,enter,enter+0.245),outAmt=smooth(t,exit-0.17,exit)
        let dy=(1-inAmt)*48-outAmt*39
        layer(text,x,y+dy,size*(0.981+0.019*inAmt),inAmt*(1-outAmt))
    }
    func flatMode(_ mode:Bool){
        encoder.setRenderPipelineState(mode ? overlay:pipeline)
        encoder.setDepthStencilState(mode ? flat:depth)
    }
    func render(_ t:Float,_ target:MTLTexture) throws{
        let command=queue.makeCommandBuffer()!
        let fast:[ClosedRange<Float>]=[0...0.59,3.21...3.98,11.46...12.31,12.73...13.93,16.03...16.87,18.47...19.18,
                                       20.58...21.89,23.55...24.31,27.49...28.51,29.49...30.24]
        if config.cover || !(config.customShutter ?? fast).contains(where:{$0.contains(t)}) {
            expose(t,target,command)
        } else {
            for (k,tmp) in samples.enumerated() {
                expose(max(0,t+Float(k-2)*0.0031),tmp,command)
            }
            let p=MTLRenderPassDescriptor()
            p.colorAttachments[0].texture=target
            p.colorAttachments[0].loadAction = .dontCare
            p.colorAttachments[0].storeAction = .store
            let mixer=command.makeRenderCommandEncoder(descriptor:p)!
            mixer.setRenderPipelineState(shutter)
            for (k,tmp) in samples.enumerated() {mixer.setFragmentTexture(tmp,index:k)}
            mixer.drawPrimitives(type:.triangle,vertexStart:0,vertexCount:3)
            mixer.endEncoding()
        }
        command.commit();command.waitUntilCompleted()
        if let e=command.error{throw e}
    }
    func expose(_ t:Float,_ target:MTLTexture,_ command:MTLCommandBuffer){
        frame=V4(t,width,height,0)
        let pass=MTLRenderPassDescriptor()
        let color=pass.colorAttachments[0]!
        color.loadAction = .clear;color.clearColor=MTLClearColorMake(0,0,0,0)
        color.storeAction = .multisampleResolve;color.texture=buffer;color.resolveTexture=target
        pass.depthAttachment.texture=z;pass.depthAttachment.loadAction = .clear
        pass.depthAttachment.clearDepth=1;pass.depthAttachment.storeAction = .dontCare
        encoder=command.makeRenderCommandEncoder(descriptor:pass)!
        encoder.setCullMode(.none)
        flatMode(true)
        let impact = pow(max(0,cos(t*pi/4)),96)
        if !config.customBackdrop {
            draw(quad(width/2,height/2,width,height),workshop.quad(),0,white,V4(config.cover ? 0.15 : impact,0,0,0))
        }
        if config.cover { cover(t) } else { choreography(t) }
        encoder.endEncoding()
    }
    func still(_ t:Float,_ name:String)throws {
        let d=MTLTextureDescriptor.texture2DDescriptor(pixelFormat:.bgra8Unorm,width:config.w,height:config.h,mipmapped:false)
        d.storageMode = .shared;d.usage = .renderTarget
        let image=dev.makeTexture(descriptor:d)!
        try render(t,image)
        var data=Data(count:config.w*config.h*4)
        data.withUnsafeMutableBytes { dst in
            image.getBytes(dst.baseAddress!,bytesPerRow:config.w*4,from:MTLRegionMake2D(0,0,config.w,config.h),mipmapLevel:0)
        }
        let pic=CGImage(width:config.w,height:config.h,bitsPerComponent:8,bitsPerPixel:32,bytesPerRow:config.w*4,
            space:CGColorSpace(name:CGColorSpace.sRGB)!,bitmapInfo:CGBitmapInfo(rawValue:CGBitmapInfo.byteOrder32Little.rawValue|CGImageAlphaInfo.premultipliedFirst.rawValue),provider:CGDataProvider(data:data as CFData)!,decode:nil,shouldInterpolate:true,intent:.defaultIntent)!
        let png=NSBitmapImageRep(cgImage:pic).representation(using:.png,properties:[:])!
        try png.write(to:folder.appendingPathComponent(name))
    }
    func pose(_ x:Float,_ y:Float,_ w:Float,_ pitch:Float,_ yaw:Float,_ roll:Float,_ z:Float=0)->M4{
        let k=(3150-z)/3150
        let center=tr((x-width/2)*k,(height/2-y)*k,z)
        return center*rz(roll)*ry(yaw)*rx(pitch)*scale(w*k,w*k,w*k)
    }
    func phone(_ screen:String,_ model:M4,_ marker:V4=blank,_ accent:V4=blank) {
        let tex=image(screen)
        let ratio=Float(tex.height)/Float(tex.width)
        let pad=screen.hasPrefix("ipad"), droid=screen.hasPrefix("android")
        let d:Float=pad ? 0.043 : 0.116
        let margin:Float=pad ? 0.047 : 0.033
        let view:Float=1-2*margin,h=ratio*view+margin*2
        let r:Float=pad ? 0.067 : droid ? 0.106 : 0.154
        draw(model,workshop.body(1,h,r,d,0.013),1,droid ? graphite:chrome)
        draw(model*tr(0,0,d/2),workshop.body(0.981,h-0.019,r-0.009,0.013,0.006),2,rubber)
        let face=model*tr(0,0,d/2+0.0069)
        draw(face,workshop.body(view,view*ratio,r-margin),3,V4(1,0,ratio,0),marker,accent,screen)
        if !pad {
            let buttons:[(Float,Float,Float)]=droid ? [(1,0.30,0.183),(1,-0.044,0.25)] : [(-1,0.56,0.112),(-1,0.298,0.184),(-1,0.083,0.184),(1,0.24,0.31)]
            for (sign,p,height) in buttons {
                let a=model*tr(sign*0.502,p,-0.001)*ry(sign*pi/2)
                draw(a,workshop.body(0.057,height,0.028,0.015,0.005),1,graphite)
                draw(a*tr(0,0,0.0076),workshop.body(0.044,height-0.011,0.022),1,chrome)
            }
            for side:Float in [-1,1] {
                for y:Float in [-0.795,0.795] {
                    draw(model*tr(side*0.5002,y,0)*ry(side*pi/2),workshop.body(0.106,0.019,0.007),2,V4(0.075,0.08,0.08,1))
                }
            }
            let maskHeight:Float=droid ? 0.046 : 0.078
            let pillHeight=view*ratio/2-(droid ? 0.065 : 0.063)
            let cam=face*tr(0,pillHeight,0.001)
            draw(cam,workshop.body(droid ? maskHeight : 0.266,maskHeight,maskHeight/2,0.001,0.0003),2,V4(0.001,0.002,0.006,1))
            let dot=cam*tr(droid ? 0 : 0.086,0,0.001)
            draw(dot,workshop.body(0.039,0.039,0.019),1,V4(0.039,0.058,0.074,1))
            draw(dot*tr(-0.005,0.006,0.001),workshop.body(0.016,0.016,0.008),1,V4(0.135,0.171,0.212,1))
        }
    }
    func fold(_ screen:String,_ model:M4,_ progress:Float,_ marker:V4=blank){
        // The left wing's *back* is the 884 x 2208 cover display. Its front
        // carries the left half of the 1768 x 2208 display on the same hinge.
        let w:Float=0.5,border:Float=0.026,h=(w-border)*2208/884+2*border
        let thickness:Float=0.039,r:Float=0.052
        let unfolded=1-progress
        let hinge=model*tr(-0.25*unfolded,0,0)
        let x:Float=0.25,depth:Float=0.024
        let right=hinge*tr(x,0,-depth)
        let left=hinge*ry(unfolded*pi)*tr(-x,0,-depth)
        draw(hinge*tr(0,0,-0.029),workshop.body(0.041,h-0.002,0.012,0.041,0.016),1,graphite)
        func wing(_ block:M4,_ isLeft:Bool){
            let sign:Float=isLeft ? 1 : -1
            draw(block,workshop.body(w,h,r,thickness,0.003,isLeft,!isLeft),1,chrome)
            draw(block*tr(sign*0.005,0,0.020),workshop.body(w-0.01,h-0.02,r-0.01,0.005,0.0025,isLeft,!isLeft),2,rubber)
            let m=block*tr(sign*border/2,0,0.0228)
            draw(m,workshop.body(w-border,h-2*border,r-border,0,0,isLeft,!isLeft),3,V4(0.5,isLeft ? 0 : 0.5,2208/1768,1),marker,blank,screen)
        }
        wing(left,true);wing(right,false)
        let back=left*ry(pi)
        draw(back*tr(0,0,0.0185),workshop.body(w-0.009,h-0.009,r-0.006,0.006,0.0025),2,rubber)
        let outerView=w-0.034
        draw(back*tr(0,0,0.022),workshop.body(outerView,outerView*2208/884,r-0.017),3,V4(1,0,2208/884,0),blank,blank,"cover-filter")
        draw(back*tr(0,h/2-0.060,0.0225),workshop.body(0.021,0.021,0.0105),2,rubber)
        for y:Float in [0.15,0.31] {
            draw(right*tr(0.252,y,0)*ry(pi/2),workshop.body(0.025,0.124,0.011,0.006,0.002),1,chrome)
        }
    }
}
