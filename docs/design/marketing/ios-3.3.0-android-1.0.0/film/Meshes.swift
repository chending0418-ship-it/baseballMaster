import Foundation
import Metal
import simd

typealias V2 = SIMD2<Float>
typealias V3 = SIMD3<Float>
typealias V4 = SIMD4<Float>
typealias M4 = simd_float4x4
let I = matrix_identity_float4x4
let pi = Float.pi
func tr(_ x:Float,_ y:Float,_ z:Float) -> M4 {
    var m = I
    m.columns.3 = V4(x,y,z,1)
    return m
}
func scale(_ x:Float,_ y:Float,_ z:Float) -> M4 { M4(diagonal:V4(x,y,z,1)) }
func turn(_ angle:Float, _ axis:V3) -> M4 { M4(simd_quatf(angle:angle,axis:axis)) }
func rx(_ v:Float) -> M4 { turn(v,V3(1,0,0)) }
func ry(_ v:Float) -> M4 { turn(v,V3(0,1,0)) }
func rz(_ v:Float) -> M4 { turn(v,V3(0,0,1)) }
struct Vertex {
    var p:V4, n:V4, uv:V4
    init(_ q:V3,_ n:V3,_ uv:V2){
        self.p=V4(q,1)
        self.n=V4(n,0)
        self.uv=V4(uv.x,uv.y,0,0)
    }
}
final class Geometry {
    let vertices: MTLBuffer
    let indices: MTLBuffer
    let count:Int
    init(_ device:MTLDevice,_ v:[Vertex],_ i:[UInt32]){
        vertices=device.makeBuffer(bytes:v,length:v.count*MemoryLayout<Vertex>.stride)!
        indices=device.makeBuffer(bytes:i,length:i.count*4)!
        count=i.count
    }
}
struct Mesh {
    var v=[Vertex](), idx=[UInt32]()
    mutating func patch(_ nx:Int,_ ny:Int,_ f:(Float,Float) -> Vertex) {
        let start=UInt32(v.count)
        for y in 0...ny {
            for x in 0...nx {
                v.append(f(Float(x)/Float(nx),Float(y)/Float(ny)))
                if x>0 && y>0 {
                    let top=start+UInt32((y-1)*(nx+1)+x-1), bot=top+UInt32(nx+1)
                    idx += [top,bot,top+1,bot,bot+1,top+1]
                }
            }
        }
    }
    mutating func rectangle(_ width:Float,_ height:Float,_ radius:Float,_ depth:Float,_ fillet:Float,
                            _ left:Bool=true,_ right:Bool=true) {
        let corners=24, bevel=6
        let w=width/2,h=height/2,d=depth/2
        let rings=(0...bevel).map { i -> Float in (pi/2)*(1-Float(i)/Float(bevel)) }
        var profiles = depth>0 ? rings.map { a in V4(fillet*(1-cos(a)),d-fillet+fillet*sin(a),cos(a),sin(a)) } : [V4(0,0,0,1)]
        if depth>0 {
            profiles += rings.reversed().map { a in V4(fillet*(1-cos(a)),-d+fillet-fillet*sin(a),cos(a),-sin(a)) }
        }
        let side=4*(corners+1)
        for (j,q) in profiles.enumerated() {
            let head=UInt32(v.count)
            for k in 0..<4 {
                let sign=V2(k==0 || k==3 ? 1 : -1,k<2 ? 1 : -1)
                let cornerRadius:Float=sign.x>0 ? (right ? radius : 0.003) : (left ? radius : 0.003)
                let r=min(cornerRadius,min(w,h))
                let base=sign*V2(w-r,h-r)
                for a in 0...corners {
                    let angle=Float(k)*pi/2+Float(a)/Float(corners)*pi/2
                    let unit=V2(cos(angle),sin(angle))
                    let xy=base+max(0,r-q.x)*unit
                    v.append(Vertex(V3(xy,q.y),V3(unit*q.z,q.w),V2(0.5+xy.x/width,0.5-xy.y/height)))
                }
            }
            for k in 0..<side {
                let a=head+UInt32(k), b=head+UInt32((k+1)%side)
                if j>0 {
                    let c=a-UInt32(side),e=b-UInt32(side)
                    idx += [a,b,c,b,e,c]
                }
                if k>0 && k<side-1 && (j==0 || j==profiles.count-1) {
                    idx += j==0 ? [head,a,b] : [head,b,a]
                }
            }
        }
    }
    static func quad() -> Mesh {
        var m=Mesh()
        m.patch(1,1) { Vertex(V3($0-0.5,0.5-$1,0),V3(0,0,1),V2($0,$1)) }
        return m
    }
}
final class Workshop {
    let device: MTLDevice
    var items=[String:Geometry]()
    init(_ d: MTLDevice){device=d}
    func geometry(_ key:String,_ make:()->Mesh) -> Geometry {
        if let g=items[key]{return g}
        let m=make()
        let g=Geometry(device,m.v,m.idx)
        items[key]=g
        return g
    }
    func body(_ width:Float,_ height:Float,_ radius:Float,_ depth:Float=0,_ fillet:Float=0,_ left:Bool=true,_ right:Bool=true)-> Geometry {
        let key="\(width)-\(height)-\(radius)-\(depth)-\(fillet)-\(left)-\(right)"
        return geometry(key) {
            var m=Mesh()
            m.rectangle(width,height,radius,depth,fillet,left,right)
            return m
        }
    }
    func quad() -> Geometry { geometry("quad"){Mesh.quad()} }
}
