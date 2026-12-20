import Foundation
import simd

extension Camera {
    func route(_ t:Float){
        let arrive=smooth(t,7.34,8.04), pull=smooth(t,9.48,10.19)
        let b=smooth(t,10.54,11.76), exit=smooth(t,14.69,15.44)
        let press=sin(pi*smooth(t,9.22,9.63))+sin(pi*smooth(t,12.26,12.73))
        let x=540+1285*(1-arrive)-1298*exit+18*sin(t)
        let y=1017-221*pull+509*b+79*exit
        let m=pose(x,y,519+292*pull+16*b,-0.05+0.11*pull,0.03+0.76*(1-arrive)-0.74*exit+0.112*cos(t*1.46),
                   -0.23*(1-arrive)+0.037*cos(t*1.45)+0.31*exit,-42*press)
        if t<9.51 { phone("iphone-tournament",m,blank,focus(0.597,0.939,8.43,0.83,t,0.092)) }
        else if t<12.51 {phone("iphone-tournament",m,focus(0.76,0.47,12.03,0.51,t))}
        else {phone("iphone-cup",m)}
    }
    func foldView(_ t:Float){
        let entry=smooth(t,14.72,15.42), open=smooth(t,15.69,16.84), exit=smooth(t,18.48,19.20)
        let rot=sin(pi*open)
        let x=540+1238*(1-entry)-1392*exit+69*rot
        let y=1044+4*open-131*exit
        let m=pose(x,y,932-26*open,0.061-0.132*open,0.34-0.52*open-0.62*rot-0.65*exit,
                   0.064-0.096*open-0.32*(1-entry)+0.28*exit)
        fold("fold-open-statistics",m,open)
    }
    func playerView(_ t:Float){
        let enter=smooth(t,18.49,19.2), push=smooth(t,19.96,21.19), exit=smooth(t,22.36,23.03)
        let x=558+1243*(1-enter)+20*push-1323*exit
        let m=pose(x,1213-580*push,719+238*push,-0.057+0.136*push,0.42-0.315*enter-0.186*push-0.61*exit,
                   -0.38*(1-enter)+0.026-0.041*push+0.21*exit)
        let beam=focus(0.644,0.688,21.21,0.81,t,0.075)
        let second=focus(0.365,0.732,21.82,0.74,t,0.071)
        phone("iphone-player",m,blank,t<21.89 ? beam : second)
    }
    func variant(_ t:Float){
        let entry=smooth(t,22.38,23.07), cut=smooth(t,24.72,25.37)
        let leave=smooth(t,27.09,27.91),w=773-92*cut+43*leave
        let x=551+1189*(1-entry)-1305*leave
        let y=config.versions ? 1289-64*cut : 588+601*cut
        let p=pose(x,y,w,0.081-0.134*cut,0.51-0.38*entry-0.21*cut-0.62*leave,
                   -0.30*(1-entry)+0.038-0.10*cut+0.29*leave,-98*sin(pi*cut))
        if config.versions{
            phone(t<25.01 ? "android-scorer":"android-shared-statistics",p)
        }else if t<25.01 {
            phone("iphone-new-game-cup",p,focus(0.737,0.754,23.77,0.70,t))
        }else{phone("iphone-scheduled-tournament",p)}
    }
    func finish(_ t:Float){
        let k=smooth(t,27.12,27.95), out=smooth(t,29.43,30.06)
        if t>=29.97{return}
        let group=tr(0,0,-1120*out)
        let x=1-k
        phone("ipad-tournament",group*pose(612+1160*x,958+331*x,690,-0.075,-0.13-0.65*x,-0.044,-500))
        phone("iphone-tournament",group*pose(246+1441*x,1161+258*x,369,0.018,0.328,0.113+0.45*x,60))
        phone("android-personal",group*pose(847+1671*x,1221+445*x,319,0.069,-0.34,-0.09-0.38*x,291))
    }
    func copy(_ t:Float) {
        let light=smooth(t,7.45,7.98)*(1-smooth(t,27.44,27.9))
        let limit=V4(0.141+0.077*light,0.25+0.035*light,0.817-0.031*light,0.907-0.06*light)
        draw(quad(540,960,1080,1920),workshop.quad(),7,V4(0.022,0.117,0.124,0.999),limit)
        if t>29.47 {draw(quad(540,960,1080,1920),workshop.quad(),10,V4(0,0,0,smooth(t,29.47,29.94)))}
        let product=smooth(t,29.58,30.00)
        let parent=smooth(t,29.71,30.25)
        layer("product",540,mix(116,827,product),mix(0.667,1.128,product))
        layer("parent",mix(191,540,parent),mix(height-80,1060,parent),mix(0.379,0.75,parent))
        layer("sample",884,height-80,1,1-smooth(t,29.48,29.66))
        if t>=29.94{return}
        func text(_ k:String,_ sub:String,_ a:Float,_ b:Float){
            label(k,277,t,a,b)
            label(sub,393,t,a+0.09,b)
        }
        text(config.versions ? "headW":"headX",config.versions ? "hookW":"hookX",-0.41,2.96)
        text("drop","drop2",2.96,5.20)
        text("cupTitle","cupSub",5.20,7.69)
        text("look","look2",7.69,9.76)
        text("all","all2",9.76,11.29)
        text("see","see2",11.29,12.90)
        text("record","record2",12.90,15.19)
        text("unfold","unfold2",15.19,18.87)
        text("seek","seek2",18.87,20.67)
        text("batted","batted2",20.67,22.76)
        text(config.versions ? "nextW":"nextX",config.versions ? "nextW2":"nextX2",22.76,25.14)
        text(config.versions ? "team":"planned",config.versions ? "team2":"planned2",25.14,27.52)
        label("end",279,t,27.52,29.69)
        label("end2",417,t,27.64,29.72)
        if config.versions { label("versions",1675,t,27.78,29.72) }
        let starts:[Float]=[7.67,12.88,18.87,22.76,27.51]
        if t>=starts[0] && t<starts[4] {
            let idx=(0..<4).first{t<starts[$0+1]} ?? 3
            let u=(t-starts[idx])/(starts[idx+1]-starts[idx])
            let alpha=smooth(t,7.68,8.11)*(1-smooth(t,27,27.51))
            let four=config.versions ? "four":"fourX"
            layer(["one","two","three",four][idx],540,1659,1,alpha)
            for k in 0...3 {
                let x=Float(k)*108+378
                draw(quad(x,1708,95,4),workshop.quad(),9,V4(1,1,1,0.23*alpha))
                let l=95*saturate(Float(idx-k)+u)
                if l>0.1{draw(quad(x-47.5+l/2,1708,l,4),workshop.quad(),9,V4(lime.x,lime.y,lime.z,alpha))}
            }
        }
    }
    func choreography(_ t:Float) {
        if t<8.01 {launch(t)} else {night(0.68)}
        flatMode(false)
        if t>=7.33 && t<15.46{route(t)}
        if t>=14.71 && t<19.21{foldView(t)}
        if t>=18.48 && t<23.06{playerView(t)}
        if t>=22.34 && t<27.94{variant(t)}
        if t>=27.11{finish(t)}
        flatMode(true)
        copy(t)
    }
}
