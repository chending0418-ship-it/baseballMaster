import Foundation
import simd
extension Camera {
    var home:V2 {V2(540,config.cover ? 1234 : 1480)}
    var inks:[V4] {[V4(0.83,0.99,0.36,1),V4(1,0.65,0.31,1),V4(0.31,1,0.84,1)]}
    func night(_ dim:Float){
        flatMode(true)
        let stadium=image("night")
        let h=Float(stadium.height)*1081/Float(stadium.width)
        draw(quad(540,home.y-0.27*h,1082,h+3),workshop.quad(),15,white,V4(dim,0,0,0),blank,"night")
    }
    func pool(_ pos:V2,_ w:Float,_ h:Float,_ ink:V4,_ amp:Float,_ wave:Float=0,_ edge:Float=0) {
        if amp<=0{return}
        draw(quad(pos.x,pos.y,w,h),workshop.quad(),13,V4(ink.x,ink.y,ink.z,amp),V4(wave,edge,0,0))
    }
    func dash(_ p:V2,_ q:V2,_ w:Float,_ col:V4,_ amp:Float){
        if amp<0.009{return}
        let delta=q-p
        draw(quad((p.x+q.x)/2,(p.y+q.y)/2,length(delta)+0.8,w,-atan2(delta.y,delta.x)),workshop.quad(),14,V4(col.x,col.y,col.z,amp))
    }
    func stillTicket(_ i:Int,_ m:M4,_ shine:Float){
        let rim=inks[i]
        draw(m,workshop.body(1,0.253,0.021,0.023,0.005),1,chrome)
        draw(m*tr(0,0,0.0116),workshop.body(0.993,0.246,0.019),9,rim)
        draw(m*tr(0,0,0.012),workshop.body(0.983,0.24,0.016),12,white,V4(shine,0,0,0),blank,"ticket0\(i+1)")
    }
    func sparks(_ t:Float,_ alpha:Float) {
        if alpha<0.001{return}
        for i in 0..<115 {
            let j=Float(i)
            let rad=j*2.399,rand=sin(j*98.14)*0.5+0.5, u=t*(0.59+0.5*rand)
            if u>1 || u<0{continue}
            let x=cos(rad)*(160+540*rand), y=sin(rad)*340-768
            func at(_ z:Float)->V2{
                home+V2(x*(1-exp(-3.4*z)),y*2.13*z+939*z*z)
            }
            dash(at(u),at(max(0,u-0.016)),6+rand*9,inks[i%3],alpha*(1-smooth(u,0.35,1)))
        }
    }
    func seed(_ i:Int,_ t:Float)->V2{
        let x:[Float]=[449,619,451],y:[Float]=[598,860,1120]
        let wait=Float(i)*0.40
        let k=smooth(t,-0.73+wait,0.19+wait), delta=1-k
        let side:Float=i==1 ? 1 : -1
        return V2(x[i]+side*1090*delta+25*sin(1.35*t+wait*8),y[i]-delta*415+17*cos(1.89*t+wait*7))
    }
    func path(_ i:Int,_ u:Float,_ origin:V2)->V2{
        let offset:[Float]=[-1,1,-0.49]
        let v=saturate(u)
        let swing=sin(pi*v)
        let fall=(v*0.62+v*v*0.38)
        let bend=V2(287*offset[i]*swing,(-160+Float(i)*40)*swing)
        return origin+(home-origin)*fall+bend
    }
    func launch(_ t:Float){
        night(0.08+0.6*smooth(t,7.43,8))
        let blast=smooth(t,4.75,5.11)
        let rise=smooth(t,4.98,5.88)
        let exit=smooth(t,7.36,7.99)
        var flights:[(Int,M4)]=[]
        for i in 0..<3 {
            let n=Float(i),start=2.86+n*0.42, flight=saturate((t-start)/1.32)
            let u=flight*flight*(1.6-0.60*flight)
            let entry=1-smooth(t,-0.73+n*0.40,0.19+n*0.40)
            let anchor=seed(i,min(start,t))
            let pos=path(i,u,anchor)
            let sign:Float=i==1 ? 1 : -1
            let w=(730-66*entry)*(1-smooth(u,0.03,1))
            let tint=inks[i]
            if t>start-0.28 && t<start+1.87 {
                let tail=smooth(t,4.94,5.41)
                let end=smooth(t,start-0.28,start+1.34)
                for j in 0..<40 {
                    let v=Float(j)/40
                    let a=mix(tail,end,v), b=mix(tail,end,v+0.025)
                    if b<a+0.00001 {continue}
                    let p=path(i,a,anchor),q=path(i,b,anchor)
                    dash(p,q,26+34*v,tint,0.28+v*0.70)
                    dash(p,q,6,white,v*0.65)
                }
            }
            let hit=saturate((t-start-1.30)/0.6)
            if hit>0 && hit<1 {pool(home,1390,457,tint,(1-hit)*0.97,hit*0.93,1)}
            if w<0.9{continue}
            pool(pos,1.48*w,0.61*w,tint,0.18+0.46*u)
            let pitch=0.12*sin(t*1.28+n)-0.64*sin(u*pi)
            let yaw=sign*(0.17+0.09*cos(t*2+n)+entry*1.32+u*2.3)
            let roll=sign*(-0.081+0.022*n)+sin(t*1.4+n)*0.042+sign*(u*1.87+0.54*entry)
            flights.append((i,pose(pos.x,pos.y,w,pitch,yaw,roll,250-n*310+entry*770-830*u)))
        }
        pool(home,1300,612,inks[0],blast*(0.94-0.47*rise)*(1-exit))
        let spot=V2(home.x,home.y-478*rise)
        pool(spot,1530,1710,inks[1],0.28*rise*(1-exit))
        sparks(t-4.97,1-exit)
        flatMode(false)
        for (i,m) in flights{stillTicket(i,m,(t-Float(i)*0.49)*0.90-0.52)}
        if rise>0 {
            let y=home.y-474*rise-31*sin(pi*rise)-28*sin((t-5)*1.24)+340*exit
            let w=(884+46*cos(t*1.67))*rise*(1+0.87*exit)
            let m=pose(540-1360*exit,y,w,0.116,-2.52*(1-rise)+0.30*cos(t*2.18)-exit,0.031*sin(2*t)+0.54*exit,249)
            trophy(m)
        }
        flatMode(true)
        let flash=0.83*blast*(1-smooth(t,5.095,5.51))
        pool(home+V2(0,-122),2050,1710,white,flash*1.4)
        pool(home+V2(0,-130),2790,67,white,flash*1.2)
        let glint=smooth(t,5.7,6.34)*(1-smooth(t,6.34,7.0))
        pool(V2(485+420*(t-6),636),440,14,white,glint)
    }
    // Poster key visual in 3:4. Tickets and the cup use the same optics as the movie.
    func cover(_ t:Float){
        night(0.19)
        pool(home,1163,384,inks[0],0.8,0.64,0.55)
        let target=home+V2(0,-104)
        let p=[V2(357,533),V2(714,700),V2(342,862)]
        for i in 0..<3{
            let a=p[i],s:Float=i==1 ? 1 : -1
            func b(_ u:Float)->V2 {a+(target-a)*u+V2(237*s*sin(pi*u),-95*sin(pi*u))}
            for k in 0..<35 {
                let v=Float(k)/35
                dash(b(v),b(v+1/35),32,inks[i],0.88)
                dash(b(v),b(v+1/35),6,white,0.75)
            }
        }
        sparks(0.56,0.55)
        flatMode(false)
        for i in 0..<3{
            let s:Float=i==1 ? 1 : -1
            stillTicket(i,pose(p[i].x,p[i].y,579,-0.09,0.22*s,0.073 * -s,Float(i) * -90),2)
        }
        trophy(pose(553,1084,344,0.095,0.19,0.03,499))
        flatMode(true)
    }
}
