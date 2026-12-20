import Foundation
import simd
// Time is in seconds. Actions match the areas selected in the native simulator images.
// The scorekeeper screens are printed onto the device glass at their native aspect.
extension Camera {
    func header(_ t:Float) {
        flatMode(true)
        // Bring the two original brand marks into the closing frame once.
        // The product settles on the bat hit, BM on the last note at 30.25 s.
        let product = smooth(t,29.58,30.00)
        let parent = smooth(t,29.71,30.25)
        layer("product",540,mix(115,827,product),mix(0.667,1.128,product))
        layer("parent",mix(191,540,parent),mix(height-80,1060,parent),mix(0.379,0.75,parent))
        layer("sample",873,height-80,1,1-smooth(t,29.48,29.66))
    }
    func cover(_ t:Float){
        flatMode(false)
        phone("ipad-player",pose(629,1012,716,0.073,-0.256,-0.122,-490))
        phone("iphone-tournament",pose(351,1024,466,-0.04,0.35,0.127,228))
        flatMode(true)
        draw(quad(540,height/2,1080,height),workshop.quad(),7,V4(0.024,0.117,0.118,0.99),V4(0.2,0.33,0.797,0.906))
        header(t)
        layer("intro",540,254,1.08)
        layer("question",563,373,0.955)
    }
    func opening(_ t:Float){
        let lift=smooth(t,-0.42,0.94)
        let arc=smooth(t,0.62,3.64)
        let push=smooth(t,3.22,4)
        let tablet=pose(759-114*lift+25*arc+956*push,1116-51*lift+31*arc,686+29*lift,
                        0.208-0.11*lift,-0.91+0.48*lift+0.31*arc,-0.145+0.042*arc-0.23*push,-490)
        phone("ipad-player",tablet)
        let x=mix(267+97*lift-42*arc,569,push)
        let y=mix(1210-74*lift+42*arc,1345,push)
        let w=mix(423+68*lift+20*arc,810,push)
        let p=mix(-0.18+0.126*lift,-0.07,push)
        let a=mix(1.1-0.76*lift-0.285*arc,-0.334,push)
        let m=pose(x,y,w,p,a,0.16-0.073*arc,228*(1-push))
        phone("iphone-tournament",m)
    }
    func phoneSteps(_ t:Float) {
        let glide=smooth(t,3.84,5.4), descent=smooth(t,5.94,8.84)
        let rise=smooth(t,9.88,10.65), exit=smooth(t,11.45,12.31)
        let first=smooth(t,5.60,5.93)-smooth(t,5.93,6.25)
        let second=smooth(t,9.61,9.93)-smooth(t,9.93,10.24)
        let w=808+84*glide-71*descent+169*rise-40*exit
        let x=570-54*glide+17*descent+45*rise-1405*exit
        let y=1348-185*glide-220*descent+268*rise
        let angle = -0.34+0.21*glide+0.26*descent-0.21*rise
        let p = -0.07+0.139*descent+0.04*rise
        let k=0.087-0.06*glide-0.044*descent+0.051*rise+0.29*exit
        let m=pose(x,y,w,p,angle-0.75*exit,k,-46*(first+second))
        if t<5.93 {
            phone("iphone-all-games",m,focus(0.815,0.235,5.38,0.58,t,0.074))
        } else if t<9.93 {
            phone("iphone-tournament",m,focus(0.83,0.502,9.38,0.58,t,0.081))
        } else {
            phone("iphone-cup",m)
        }
    }
    func unfolding(_ t:Float) {
        let slide=smooth(t,11.49,12.27)
        let flip=smooth(t,12.65,14.05)
        let tap=smooth(t,14.15,14.48)-smooth(t,14.48,14.74)
        let push=smooth(t,14.58,16.36)
        let leaving=smooth(t,16.10,16.83)
        let x=1640-1145*slide+53*flip+154*push-1413*leaving
        let y=999-47*slide+48*flip-27*push
        let w=977-30*flip+432*push-26*tap
        let offset=sin(pi*flip)
        let m=pose(x,y,w,-0.075+0.09*flip+0.092*push,0.34-0.27*flip-0.78*offset-0.18*push-0.57*leaving,
                   -0.103+0.109*flip+0.029*push-0.17*leaving)
        fold(t<14.48 ? "open-filter":"open-cup",m,flip,focus(0.505,0.893,13.99,0.49,t,0.071))
    }
    func padFocus(_ t:Float) {
        let slip=smooth(t,16.04,16.83)
        let zoom=smooth(t,16.92,18.2)
        let tap=smooth(t,18.03,18.44)-smooth(t,18.44,18.67)
        let detail=smooth(t,18.4,19.16)
        let tracking=smooth(t,20.55,21.91)
        let seek=smooth(t,21.97,24.12)
        let exit=smooth(t,23.56,24.26)
        let x=1947-1414*slip+35*zoom+349*detail-780*tracking-53*seek-1463*exit
        let y=980-388*zoom+854*detail-47*tracking-68*seek
        let w=911+174*zoom+586*detail+117*tracking+107*seek-24*tap
        let roll = -0.089+0.067*zoom-0.012*detail+0.055*tracking+0.212*exit
        let m=pose(x,y,w,-0.17+0.133*zoom+0.091*detail-0.111*tracking,0.55-0.388*slip-0.271*zoom+0.105*detail-0.147*tracking,roll)
        if t<18.44 {
            phone("ipad-cup",m,focus(0.903,0.979,17.93,0.53,t,0.058))
        } else {
            let high=focus(0.820,0.339,21.96,0.89,t,0.052)
            let low=focus(0.677,0.380,22.72,0.94,t,0.052)
            phone("ipad-player",m,blank,t<22.72 ? high : low)
        }
    }
    func handoff(_ t:Float) {
        let open=smooth(t,23.85,24.89), arrive=smooth(t,23.5,24.27)
        let pass=smooth(t,24.92,26.9)
        let exit=smooth(t,27.45,28.31)
        let w=503-90*pass
        let x=313-59*(1-open)-33*pass-914*exit+1487*(1-arrive)
        let z=61-826*pass
        let pos=pose(x,1128-124*pass,w,-0.11+0.15*pass,-0.21+0.22*pass-0.27*exit,0.10+0.074*pass+0.26*exit,z)
        phone("iphone-player",pos)
        let q=pose(895-113*open-43*pass+968*exit+1364*(1-arrive),1003+116*pass,365+145*pass,
                   0.114-0.176*pass,0.48-0.245*open+0.093*pass,-0.19+0.134*pass-0.4*exit,-735+864*pass)
        phone("android-player",q)
    }
    func close(_ t:Float) {
        if t >= 29.94 { return }
        let pull = smooth(t,29.44,30.03)
        let camera = tr(0,-54*pull,-1250*pull)
        let arrive=smooth(t,27.57,28.51)
        let float=smooth(t,28.51,32)
        let z=1741-803*arrive-16*float
        let m=pose(575-39*float,z,577+33*float,0.073-0.06*float,-0.244+0.21*float,-0.062+0.045*float,-391)
        phone("ipad-player",camera*m)
        let n=pose(243+19*float,2171-916*arrive-20*float,332+30*float,-0.06,0.39-0.15*float,0.153-0.047*float,200)
        phone("iphone-tournament",camera*n)
        let r=pose(825-22*float,2436-1165*arrive-30*float,342+23*float,-0.071,-0.30-0.1*float,-0.042-0.029*float,385)
        phone("android-tournament",camera*r)
    }
    func captions(_ t:Float) {
        let upper=smooth(t,3.65,4.36)-smooth(t,23.57,24.27)
        let under=smooth(t,11.6,12.3)-smooth(t,14.48,15.12)
        let fade=V4(0.139+0.047*upper,0.272+0.022*upper,0.774+0.045*under,0.893+0.015*under)
        draw(quad(540,960,1080,1920),workshop.quad(),7,V4(0.023,0.121,0.122,0.997),fade)
        if t > 29.49 {
            draw(quad(540,960,1080,1920),workshop.quad(),10,V4(0,0,0,smooth(t,29.49,29.94)))
        }
        header(t)
        if t >= 29.94 { return }
        label("intro",281,t,-0.31,3.97,1.08)
        label("question",403,t,0.18,3.97,0.96,563)
        label("menu",294,t,3.97,5.93)
        label("years",294,t,5.93,7.98)
        label("tapteam",294,t,7.98,9.93)
        label("record",294,t,9.93,11.92)
        label("unfold",294,t,11.92,14.48)
        label("score",294,t,14.48,16.42)
        label("batter",294,t,16.42,18.48)
        label("line",294,t,18.48,20.96)
        label("locations",294,t,20.96,23.98,1,555)
        label("transfer",266,t,23.98,27.94)
        label("backup",381,t,24.15,27.94)
        label("final",256,t,27.94,29.63)
        label("final2",370,t,28.1,29.68)
        if config.versions {label("versions",1680,t,28.26,29.70,1.116)}
        let cut:[Float]=[4,8,11.9,16.4,23.94,27.96]
        if t>=4,t<27.96 {
            let alpha=smooth(t,4,4.27)*(1-smooth(t,27.48,27.96))
            let scene=(0...4).first { t<cut[$0+1] } ?? 4
            let g=Float(scene)+saturate((t-cut[scene])/(cut[scene+1]-cut[scene]))
            let tag="cap\(scene+1)"
            layer(tag,538,1670,1,alpha)
            for k in 0..<5 {
                let x=Float(k)*96+348
                let progress=saturate(g-Float(k))
                draw(quad(x,1718,86,4),workshop.quad(),9,V4(1,1,1,0.29*alpha))
                if progress>0.001 {
                    draw(quad(x-43+43*progress,1718,86*progress,4),workshop.quad(),9,V4(lime.x,lime.y,lime.z,alpha))
                }
            }
        }
    }
    func choreography(_ t:Float) {
        flatMode(false)
        if t<4 { opening(t) }
        if t>=4 && t<12.39 { phoneSteps(t) }
        if t>=11.5 && t<16.85 { unfolding(t) }
        if t>=16.04 && t<24.26 { padFocus(t) }
        if t>=23.5 && t<28.34 { handoff(t) }
        if t>=27.55 { close(t) }
        flatMode(true)
        captions(t)
    }
}
