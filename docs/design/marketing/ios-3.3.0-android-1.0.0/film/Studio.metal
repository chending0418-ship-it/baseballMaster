#include <metal_stdlib>
using namespace metal;
// px is the visible point's displacement from the optical axis.
// Stage space units equal the size of a native pixel on the z=0 focal plane.
struct Vertex { float4 point; float4 normal; float4 uv; };
struct Params {
    float4x4 model;
    float4 frame;   // seconds, canvas width / height, item type
    float4 tint;
    float4 motion;
    float4 accent;
};
struct Vary {
    float4 clip [[position]];
    float3 pos;
    float3 normal;
    float2 uv;
};
constant float f=3150.0;
vertex Vary studioVertex(uint idx [[vertex_id]], const device Vertex *v [[buffer(0)]], constant Params& b [[buffer(1)]]) {
    Vary o; float4 q=b.model*float4(v[idx].point.xyz,1.);
    float w = (f-q.z)/f;
    float z = (f-q.z)*0.00007 - 0.01;
    o.clip = float4(2.*q.xy/b.frame.yz, z, w);
    o.pos=q.xyz;
    o.normal=(b.model*float4(v[idx].normal.xyz,0.)).xyz;
    o.uv=v[idx].uv.xy;
    return o;
}
float hash(float2 p){
   float3 p3=fract(p.xyx*float3(.1031,.1030,.0973)); p3+=dot(p3,p3.yzx+33.33);
   return fract((p3.x+p3.y)*p3.z);
}
float noise(float2 p) {
    float2 i=floor(p),d=fract(p);d=d*d*(3.-2.*d);
    return mix(mix(hash(i),hash(i+float2(1,0)),d.x),mix(hash(i+float2(0,1)),hash(i+1.),d.x),d.y);
}
float line(float d,float w){return 1.-smoothstep(0.,w,abs(d));}
float2 rot(float2 p, float a){ float c=cos(a),s=sin(a);return float2(c*p.x-s*p.y,s*p.x+c*p.y); }
float3 background(float2 uv, float2 size, float t, float speed) {
    float2 px=uv*size;
    float2 d=(px-size*float2(.52,.55))/1080.;
    float2 sun=float2(.37*sin(t*.7+.8),.36*cos(t*.59+.3));
    float glow=exp(-3.8*length_squared(d-sun));
    float hue=exp(-3.*length_squared(d+sun*1.6));
    float3 c=float3(.027,.123,.128)+float3(.064,.33,.26)*glow+float3(.051,.202,.19)*hue;
    c += float3(.03,.06,.055)*exp(-3.6*length_squared(d-float2(.15,-.34)));
    // Outfield chalk lines, latitude marks and print halftones, set back behind the products.
    float2 a=rot(d,float(.175*sin(.36*t)));
    float r=length(a-float2(0,.54));
    float del=atan2(a.x,.54-a.y);
    float fading=smoothstep(.0,.4,r)*(1.-smoothstep(.80,1.08,r));
    float rails=line(r-.83,.0027)+.27*line(r-.85,.002);
    float ticks=smoothstep(.79,.795,r)*(1.-smoothstep(.82,.824,r))*line(fract(del*38.-t*.14)-.5,.075);
    float2 grid=rot(a+float2(0,.02),.785398);
    float diamond=max(abs(grid.x),abs(grid.y));
    float basepath=line(diamond-.397,.002)+line(diamond-.413,.001);
    float foul = line(abs(a.x) + a.y - .563,.0025)*smoothstep(.1,.24,r);
    float basemarker=1.-smoothstep(.018,.020,max(abs(abs(grid.x)-.397),abs(abs(grid.y)-.397)));
    float fade = smoothstep(.125,.26,uv.y)*(1.-smoothstep(.74,.96,uv.y));
    c+=(.14*rails+.2*basemarker+.12*foul+.085*basepath+.1*ticks)*fade*fading*float3(.65,.98,.66);
    float2 lattice=rot(d,.31)*88.;
    float dots=1.-smoothstep(.03,.17,length(fract(lattice)-.5));
    c+=float3(.064,.11,.09)*dots*smoothstep(.29,.64,length(d-float2(.1,.1)))*fade;
    // Raking stadium lights. Thin moving lines lead into the cut on each downbeat.
    float2 u=rot(d,-.70);
    float w=u.x+.2*sin(t*.5);
    c+=float3(.15,.31,.22)*exp(-10.*abs(w+.42))*fade*.38;
    float ln=fract((w+t*.12)*2.)-.5;
    float fall=fract(u.y*.9+t*.25);
    c+=float3(.17,.24,.09)*line(ln,.002)*fade*(1.-fall);
    float2 sr=rot(d,-.76);
    float scroll=fract(sr.y*.5+t*.77 + hash(floor(sr.xx*99.)));
    float dash=smoothstep(.73,.97,scroll)*smoothstep(.15,.84,hash(floor(sr.xx*99.))) * line(fract(sr.x*99.)-.5,.088);
    c+=dash*float3(.75,.86,.48)*(.072+speed*.37)*fade;
    c*=1.-.48*smoothstep(.4,1.03,length(d));
    c+=.015*(hash(px)-.5);
    return c;
}
float3 studio(float3 r,float t) {
    float3 lo=float3(.09,.11,.13);
    float3 hi=float3(.64,.73,.84);
    r.xz=rot(r.xz,.27*sin(t*.82));
    float3 env=mix(lo,hi,smoothstep(.15,.64,r.y));
    env+=float3(.86,.92,1.)*(1.-smoothstep(.02,.18,abs(r.x+.72)));
    env+=float3(.91,.95,.74)*1.3*line(.9*r.y-.3*r.z+.31*r.x-.15,.18);
    env+=float3(.34,.91,.91)*1.2*line(abs(r.x)-.98,.157);
    env+=float3(.71,.72,.73)*smoothstep(.97,1.,r.z);
    env*=.7+.30*line(fract(r.x*3.4)-.5,.17);
    return env;
}
float ring(float2 pos,float2 center, float phase, float ratio, float rad) {
    if(phase<0. || phase>1.) return 0.;
    float v = length((pos-center)*float2(1.,ratio));
    return line(v-rad*(.52+.48*(1.-pow(1.-phase,3.))),max(.003,rad*.09))*(1.-smoothstep(.65,1.,phase));
}
fragment half4 studioFragment(Vary i [[stage_in]], constant Params& b [[buffer(0)]], texture2d<float> tx [[texture(0)]]) {
    constexpr sampler tex(coord::normalized, address::clamp_to_edge, min_filter::linear, mag_filter::linear,
                          mip_filter::linear, max_anisotropy(4));
    int material=int(b.frame.w);
    float t=b.frame.x;
    float2 uv=i.uv;
    float2 output=i.clip.xy/b.frame.yz;
    float3 pos=i.pos, n=normalize(i.normal), v=normalize(float3(0.,0.,f)-pos);
    float3 r=reflect(-v,n);
    float3 c=b.tint.rgb;
    if(material==0) return half4(half3(background(uv,b.frame.yz,t,b.motion.x)),1.h);
    if(material==11) { // Gold in the stadium, with narrow softboxes and a green field reflection.
        float3 d=r;
        d.xz=rot(d.xz,.35*sin(t*1.85));
        float az=atan2(d.x,d.z);
        float key=pow(saturate(.5+.5*cos(az*4.+d.y*.8)),9.);
        float rim=pow(saturate(.5+.5*cos(az*9.+d.y*1.3)),28.);
        float floorLight=.62+.25*sin(d.y*9.)+.11*sin(d.y*27.);
        float sheen=pow(1.-abs(dot(n,v)),2.);
        float shine=key+rim*.71+1.2*line(d.y-.35,.057)+.72*line(d.y+.57,.11);
        c=c*(.18+floorLight*.41+.24*d.y+shine*.87)+sheen*float3(.35,.31,.19);
        c+=float3(.24,.34,.31)*smoothstep(.77,1.41,shine);
        c+=.024*(noise(float2(uv.x*331.,uv.y*645.))-.5);
        c*=b.motion.x;
        return half4(half3(saturate(c)),1.h);
    }
    if(material==12) { // Aurora on a laminated score ticket.
        float3 mark=tx.sample(tex,uv).rgb;
        float spec=line(uv.x+.38*uv.y-b.motion.x,.24);
        float h=pow(1.-abs(dot(n,v)),2.);
        return half4(half3(mark+.13*spec+.17*h),1.h);
    }
    if(material==13) { // Elliptical pool of light with a spreading wave.
        float rad=length(2.*uv-1.);
        float amp=(exp(-rad*rad*6.)+b.motion.y*line(rad-b.motion.x,.012))*(1.-smoothstep(.83,.999,rad));
        return half4(half3(c),half(saturate(amp*b.tint.a)));
    }
    if(material==14) { // Tapered ribbon segment and soft halo, oriented along u.
        float y=abs(uv.y-.5)*2.;
        return half4(half3(c),half((exp(-y*y*6.)*.33+.67*line(y,.12))*b.tint.a));
    }
    if(material==15) {
        float3 sky=tx.sample(tex,uv).rgb;
        float3 wash=mix(sky,sky*float3(.43,.54,.61)+float3(.012,.076,.089),b.motion.x);
        wash*=1.-.36*smoothstep(.84,.999,uv.y);
        return half4(half3(wash),1.h);
    }
    if(material==1) { // brushed, polished rail
        float3 key=studio(r,t);
        float gloss=pow(1.-abs(dot(n,v)),3.);
        float grain=noise(float2(uv.x*397.,uv.y*91.))-.5;
        c=c*clamp(key*.75+.12,0.,1.3)+float3(.15,.17,.18)*gloss+grain*.02;
    } else if(material==2) { // raised glass and rubber
        float3 key=studio(r,t);
        float gloss=pow(1.-abs(dot(n,v)),2.6);
        c=c*key+.26*key*gloss+.009;
    } else if(material==3) { // native display texture plus a focus ring in display coordinates
        float2 q=float2(uv.x*b.tint.x+b.tint.y,uv.y);
        c=tx.sample(tex,q).rgb;
        c=c*.992+.008*fmin(float3(1.),studio(r,t));
        float light=r.x-.42*r.y+.73*sin(.91*t);
        c+=.042*line(light,.51)*(1.-c);
        if(b.tint.w>.5) {
            float crease=abs(q.x-.5);
            c*=.98+.02*smoothstep(.001,.019,crease);
            c+=.013*line(crease-.014,.008);
        }
        float phase=b.motion.z;
        if(phase>=0. && phase<1.) {
            float2 a=(q-b.motion.xy)*float2(1.,b.tint.z);
            float radius=b.motion.w;
            float edge=length(a)/radius;
            float pulse=ring(q,b.motion.xy,phase,b.tint.z,radius);
            float alpha=(1.-smoothstep(.27,.9,phase))*smoothstep(.0,.12,phase);
            float lightEdge=line(edge-.52,.14)*alpha;
            float disk=(1.-smoothstep(.22,.32,edge))*alpha;
            c=mix(c,float3(.013,.09,.076),.6*alpha*line(edge-.56,.17));
            c=mix(c,float3(.02,.56,.35),clamp(disk+.7*pulse,0.,1.));
            c=mix(c,float3(.87,1.,.38),clamp(lightEdge+.96*pulse,0.,1.));
        }
        if(b.accent.z>=0. && b.accent.z<1.){
            float spot=ring(q,b.accent.xy,b.accent.z,b.tint.z,b.accent.w);
            c=mix(c,float3(.84,1.,.36),spot);
        }
    } else if(material==7) { // vignette kept under all text
        float top=1.-smoothstep(b.motion.x,b.motion.y,uv.y);
        float bot=smoothstep(b.motion.z,b.motion.w,uv.y);
        float bar=1.-smoothstep(.027,.033,abs(uv.y-.972));
        return half4(half3(c),half(b.tint.a*max(top,bot)+.01*bar));
    } else if(material==8) { // printed overlay, premultiplied by caller texture loader
        float4 ink=tx.sample(tex,uv);
        return half4(half3(ink.rgb*b.tint.rgb),half(ink.a*b.tint.a));
    } else if(material==9) {
        return half4(half3(c),half(b.tint.a));
    } else if(material==10) {
        // Quiet pine-green studio lighting, completely static through the last frame.
        float2 centered=(uv-float2(.5,.475))*float2(1.,1.778);
        float wash=exp(-2.95*dot(centered,centered));
        float3 green=mix(float3(.020,.105,.112),float3(.043,.251,.218),wash);
        return half4(half3(green),half(b.tint.a));
    }
    return half4(half3(saturate(c)),1.h);
}
// Sample the physical camera at five shutter times only for rapid translations.
vertex float4 frameCorner(uint k [[vertex_id]]) {
    return float4(k==1 ? 3. : -1., k==2 ? 3. : -1., 0., 1.);
}
fragment half4 shutter(float4 p [[position]],texture2d<half,access::read> a [[texture(0)]],
                      texture2d<half,access::read> b [[texture(1)]],texture2d<half,access::read> c [[texture(2)]],
                      texture2d<half,access::read> d [[texture(3)]],texture2d<half,access::read> e [[texture(4)]]) {
    uint2 q=uint2(p.xy);
    return (a.read(q)+b.read(q)+c.read(q)+d.read(q)+e.read(q))*.2h;
}
