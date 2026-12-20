import Foundation
import simd

// Lathed bowl and stem, two swept brass handles, a dark stepped plinth.
extension Workshop {
    func turned(_ key:String,_ outline:[V2])->Geometry {
        geometry(key) {
            var mesh=Mesh()
            for k in 1..<outline.count {
                let a=outline[k-1],b=outline[k],d=simd_normalize(b-a)
                mesh.patch(120,1){ u,v in
                    let p=a+(b-a)*v, s=sin(2*pi*u), c=cos(2*pi*u)
                    return Vertex(V3(s*p.x,p.y,c*p.x),V3(s*d.y,-d.x,c*d.y),V2(u,p.y))
                }
            }
            return mesh
        }
    }
    func arm(_ sign:Float)->Geometry {
        geometry("handle\(sign)") {
            var m=Mesh()
            let points=[V2(0.267,0.331),V2(0.518,0.471),V2(0.414,0.111),V2(0.13,0.049)]
            func point(_ q:Float) -> V2 {
                let u=1-q
                let a=points[0]*(u*u*u)+points[1]*(3*u*u*q)
                let b=points[2]*(3*u*q*q)+points[3]*(q*q*q)
                return (a+b)*V2(sign,1)
            }
            m.patch(90,24) {u,v in
                let p=point(u), t=simd_normalize(point(u+0.001)-point(u-0.001))
                let a=v*2*pi, normal=V3(t.y*cos(a),-t.x*cos(a),sin(a))
                return Vertex(V3(p,0)+normal*(0.018+0.009*sin(pi*u)),normal,V2(u,v))
            }
            return m
        }
    }
}
extension Camera {
    func trophy(_ m:M4){
        let gold=V4(1.0,0.723,0.276,1), champagne=V4(1.0,0.858,0.486,1)
        func goldPart(_ name:String,_ pts:[V2],_ tint:V4,_ strength:Float=1){
            draw(m,workshop.turned(name,pts),11,tint,V4(strength,0,0,0))
        }
        goldPart("bowl",[V2(0,-0.08),V2(0.07,-0.049),V2(0.123,-0.012),V2(0.171,0.038),
            V2(0.205,0.091),V2(0.236,0.156),V2(0.253,0.221),V2(0.268,0.308),
            V2(0.273,0.361),V2(0.28,0.39),V2(0.283,0.397)],gold)
        goldPart("inner",[V2(0.269,0.398),V2(0.24,0.201),V2(0.17,0.068),V2(0.0,-0.024)],gold,0.64)
        goldPart("rim",[V2(0.281,0.37),V2(0.288,0.376),V2(0.288,0.397),V2(0.284,0.404),V2(0.268,0.404),V2(0.265,0.397)],champagne)
        goldPart("band",[V2(0.267,0.3),V2(0.271,0.306),V2(0.272,0.313),V2(0.268,0.314)],champagne)
        goldPart("foot",[V2(0,-0.333),V2(0.169,-0.333),V2(0.175,-0.325),V2(0.175,-0.31),V2(0.158,-0.30),
            V2(0.112,-0.288),V2(0.084,-0.265),V2(0.058,-0.219),V2(0.048,-0.17),
            V2(0.052,-0.129),V2(0.07,-0.092),V2(0.093,-0.066),V2(0.09,-0.044),V2(0,-0.036)],gold)
        goldPart("pedestal",[V2(0,-0.514),V2(0.241,-0.514),V2(0.249,-0.507),V2(0.249,-0.483),V2(0.235,-0.472),
            V2(0.207,-0.47),V2(0.207,-0.342),V2(0.201,-0.329),V2(0,-0.329)],V4(0.061,0.174,0.149,1))
        goldPart("trim",[V2(0.25,-0.494),V2(0.25,-0.482)],champagne)
        for side:Float in [-1,1]{ draw(m,workshop.arm(side),11,champagne,V4(1,0,0,0)) }
        let face=m*tr(0,0.171,0.249)*rx(0.335)
        draw(face,workshop.body(0.142,0.142,0.018,0.025,0.005),11,champagne,V4(1,0,0,0))
        draw(face*tr(0,0,0.014),workshop.body(0.116,0.116,0.012),9,V4(0.024,0.181,0.15,1))
        let diamond=face*tr(0,0,0.015)*rz(pi/4)
        for i:Float in [-1,1] {
            for j:Float in [-1,1] {
                draw(diamond*tr(0.031*i,0.031*j,0),workshop.body(0.023,0.023,0.003),9,champagne)
            }
        }
    }
}
