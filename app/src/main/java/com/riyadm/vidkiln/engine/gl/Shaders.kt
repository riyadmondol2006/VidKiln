package com.riyadm.vidkiln.engine.gl

/** GLSL shared by every pass. uv (0,0) is the top-left of the picture. */
object Shaders {
    /** Full-target pass. */
    const val FULL = """#version 300 es
in vec2 aUv; out vec2 uv; uniform float flip;
void main(){ uv=aUv; gl_Position=vec4(aUv.x*2.0-1.0,(aUv.y*2.0-1.0)*(flip>0.5?-1.0:1.0),0.0,1.0); }"""

    /** Projected quad. q[i] = xy in 0..1 canvas space and the projective weight, for corners TL, TR, BL, BR. */
    const val QUAD = """#version 300 es
in vec2 aUv; out vec2 uv; uniform vec3 q[4];
void main(){ uv=aUv; vec3 c=q[int(aUv.x+0.5)+2*int(aUv.y+0.5)]; gl_Position=vec4((c.xy*2.0-1.0)*c.z,0.0,c.z); }"""

    const val HEAD = """#version 300 es
precision highp float; precision mediump sampler2D; precision highp sampler3D; in vec2 uv; out vec4 o;
"""
    /**
     * The capital names are for effects and transitions. In SDR each stands for exactly the formula written there; in HDR it is a form that leaves highlights alone:
     * LIT adds light and SCR screens light, both only up to SDR white, so what is brighter stays; WH limits a sample to SDR white; CAP stops a boost at SDR white or the pixel's own level;
     * INV inverts without going below black; TOP overexposes up to SDR white; SST is the soft contrast curve, straight above white.
     * lim holds the darkest and brightest signal the item may have; for SDR items that is 0 to 1, and gain is then always 1, so every stage clips exactly where it does in SDR.
     */
    const val LIB = """
float hash(vec2 p){ p=fract(p*vec2(123.34,456.21)); p+=dot(p,p+45.32); return fract(p.x*p.y); }
float hash1(float n){ return fract(sin(n*12.9898)*43758.5453); }
vec2 hash2(vec2 p){ return vec2(hash(p),hash(p+17.17)); }
float noise(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*(3.0-2.0*f); return mix(mix(hash(i),hash(i+vec2(1,0)),f.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),f.x),f.y); }
float fbm(vec2 p){ float a=0.5,s=0.0; for(int i=0;i<5;i++){ s+=a*noise(p); p=p*2.03+vec2(7.1,3.7); a*=0.5; } return s; }
#ifdef HDR
float luma(vec3 c){ return max(dot(c,vec3(0.2126,0.7152,0.0722)),0.0); }
vec3 lit(vec3 a,vec3 b){ return max(min(a+b,1.0),a); }
vec3 lit(vec3 a,float b){ return lit(a,vec3(b)); }
vec3 scr(vec3 a,vec3 b){ vec3 y=clamp(b,0.0,1.0); return max(a,1.0-(1.0-clamp(a,0.0,1.0))*(1.0-y))+min(a,0.0)*(1.0-y); }
uniform vec2 lim;
float gain(vec4 c){ return lim.y>1.0?max(1.0,max(c.r,max(c.g,c.b))/max(c.a,0.001)):1.0; }
vec3 sst(vec3 c){ vec3 x=lim.y>1.0?min(c,1.0):c; return x*x*(3.0-2.0*x)+c-x; }
#define LIT(a,b) lit(a,b)
#define SCR(a,b) scr(a,b)
#define WH(x) min(x,1.0)
#define CAP(x,c) min(x,max(c,1.0))
#define INV(a,c) max(a-c,0.0)
#define TOP(x,c) max(min(x,1.0),c)
#define SST(c) sst(c)
#else
float luma(vec3 c){ return dot(c,vec3(0.2126,0.7152,0.0722)); }
#define LIT(a,b) min(a+b,1.0)
#define SCR(a,b) 1.0-(1.0-a)*(1.0-b)
#define WH(x) x
#define CAP(x,c) x
#define INV(a,c) a-c
#define TOP(x,c) clamp(x,0.0,1.0)
#define SST(c) c*c*(3.0-2.0*c)
#endif
mat2 rot(float a){ float s=sin(a),c=cos(a); return mat2(c,-s,s,c); }
vec3 rgb2hsv(vec3 c){ vec4 K=vec4(0.0,-1.0/3.0,2.0/3.0,-1.0),p=mix(vec4(c.bg,K.wz),vec4(c.gb,K.xy),step(c.b,c.g)),q=mix(vec4(p.xyw,c.r),vec4(c.r,p.yzx),step(p.x,c.r)); float d=q.x-min(q.w,q.y),e=1.0e-10; return vec3(abs(q.z+(q.w-q.y)/(6.0*d+e)),d/(q.x+e),q.x); }
vec3 hsv2rgb(vec3 c){ vec3 p=abs(fract(c.xxx+vec3(1.0,2.0/3.0,1.0/3.0))*6.0-3.0); return c.z*mix(vec3(1.0),clamp(p-1.0,0.0,1.0),c.y); }
const float PI=3.14159265;
"""

    /** Same maths as [HdrMath]: transfer curves, primaries, the SDR conversion of HDR footage. hdr: 1 HLG, 2 PQ, 3 SDR in BT.2020, 4 SDR in Display P3. pk: brightest light of the source in nits. */
    const val COLOR = """
uniform float pk;
vec3 dec(vec3 c){ return sign(c)*pow(abs(c),vec3(2.2)); }
vec3 enc(vec3 l){ return sign(l)*pow(abs(l),vec3(0.45454545)); }
vec3 pq(vec3 n){ vec3 y=pow(clamp(n,0.0,10000.0)*0.0001,vec3(0.1593017578125)); return pow((0.8359375+18.8515625*y)/(1.0+18.6875*y),vec3(78.84375)); }
vec3 unpq(vec3 e){ vec3 p=pow(max(e,0.0),vec3(0.0126833135)); return 10000.0*pow(max(p-0.8359375,0.0)/(18.8515625-18.6875*p),vec3(6.2773946360)); }
float roll(float n,float from,float to){ if(from<=to) return min(n,to); vec3 w=pq(vec3(from,n,to)); float e=min(w.y/w.x,1.0),t=w.z/w.x,k=1.5*t-0.5;
  if(e>k){ float x=(e-k)/(1.0-k),x2=x*x,x3=x2*x; e=(2.0*x3-3.0*x2+1.0)*k+(x3-2.0*x2+x)*(1.0-k)+(3.0*x2-2.0*x3)*t; } return unpq(vec3(e*w.x)).x; }
const mat3 TO709=mat3(1.660491,-0.124550,-0.018151,-0.587641,1.132900,-0.100579,-0.072850,-0.008349,1.118730);
const mat3 P3TO709=mat3(1.224940,-0.042057,-0.019638,-0.224940,1.042057,-0.078636,0.0,0.0,1.098274);
const mat3 TO2020=mat3(0.627404,0.069097,0.016391,0.329283,0.919540,0.088013,0.043313,0.011362,0.895595);
const vec3 Y2020=vec3(0.2627,0.6780,0.0593);
vec3 light(vec3 c,int hdr){ if(hdr==4) return P3TO709*dec(c); if(hdr==3) return TO709*dec(c); if(hdr==2) return TO709*unpq(c)*(1.0/203.0);
  c=max(c,0.0); vec3 l=mix(c*c/3.0,(exp((c-0.55991073)/0.17883277)+0.28466892)/12.0,step(0.5,c)); return TO709*l*(pow(max(dot(l,Y2020),1e-7),0.2)*4.92610837); }
vec3 tone(vec3 c,int hdr){ vec3 l=light(c,hdr);
#ifdef HDR
  return enc(l);
#else
  float y=dot(l,vec3(0.2126,0.7152,0.0722)),n=min(l.r,min(l.g,l.b)); if(n<0.0) l=max(y+(l-y)*(y/(y-n)),0.0);
  float m=max(l.r,max(l.g,l.b)); l*=hdr>2?1.0/max(m,1.0):roll(m*203.0,pk>0.0?pk:1000.0,203.0)/(203.0*max(m,1e-6)); return clamp(enc(l),0.0,1.0);
#endif
}
"""

    /** How far samples are from whole 10-bit numbers if the driver divides them by 1020 (as if they were 8 bits), 1023 or 1024. */
    const val SCALE = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
#extension GL_EXT_YUV_target : require
precision highp float; precision highp __samplerExternal2DY2YEXT; uniform __samplerExternal2DY2YEXT camPic; uniform vec2 size; in vec2 uv; out vec4 o;
vec3 off(vec3 v){ return abs(fract(v+0.5)-0.5); }
void main(){ vec3 y=texelFetch(camPic,ivec2(uv*size),0).xyz; o=vec4(dot(off(y*1020.0),vec3(0.66)),dot(off(y*1023.0),vec3(0.66)),dot(off(y*1023.984375),vec3(0.66)),1.0); }"""

    /** Source sampling, keying, grading. Feature blocks are switched by defines to keep simple clips cheap. */
    fun content(defs: Set<String>): String = buildString {
        append("#version 300 es\n"); if ("OES" in defs) append("#extension GL_OES_EGL_image_external_essl3 : require\n"); if ("Y2Y" in defs) append("#extension GL_EXT_YUV_target : require\n")
        append("precision highp float; precision mediump sampler2D; precision highp sampler3D; in vec2 uv; out vec4 o;\n"); if ("WIDE" in defs) append(if ("Y2Y" in defs) "precision highp __samplerExternal2DY2YEXT;\n" else "precision highp samplerExternalOES;\n"); defs.forEach { append("#define $it\n") }
        append(LIB); append(COLOR)
        append("""
#ifdef Y2Y
uniform __samplerExternal2DY2YEXT camPic; uniform int full; uniform float top;
#elif defined(OES)
uniform samplerExternalOES camPic;
#else
uniform sampler2D flatPic;
#endif
uniform mat4 texM; uniform vec4 rect; uniform vec3 pz; uniform float pza; uniform vec2 flipXY; uniform float srcRot, aspect, alpha; uniform int hdr;
uniform vec4 stab; uniform vec2 px;
#ifdef BLEND2
uniform sampler2D nextPic; uniform float nextMix;
#endif
#ifdef MATTE
uniform sampler2D mat0; uniform float mtF, mtE; uniform int minv; vec2 mu;
#endif
vec2 map(vec2 u){
  u=rect.xy+u*(rect.zw-rect.xy);
  vec2 c=u-0.5; c.x*=aspect; c=rot(pza)*c/pz.z; c.x/=aspect; u=c+0.5+pz.xy;
#ifdef STAB
  c=u-0.5; c.x*=aspect; c=rot(stab.z)*c*stab.w; c.x/=aspect; u=c+0.5+stab.xy;
#endif
  if(flipXY.x>0.5) u.x=1.0-u.x; if(flipXY.y>0.5) u.y=1.0-u.y;
#ifdef MATTE
  mu=u;
#endif
  if(srcRot>2.5) u=vec2(1.0-u.y,u.x); else if(srcRot>1.5) u=1.0-u; else if(srcRot>0.5) u=vec2(u.y,1.0-u.x);
  return u; }
vec4 fetch(vec2 u){ // straight alpha, already SDR or the HDR working signal, so neighbours can be compared with the pixel itself
#ifdef Y2Y
  // The stored BT.2020 YUV itself: drivers differ in how they turn 10-bit video into RGB. top turns a sample back into its 10-bit number.
  vec3 y=texture(camPic,(texM*vec4(u.x,1.0-u.y,0.0,1.0)).xy).xyz*top; y=full==1?vec3(y.x,y.yz-512.0)/1023.0:vec3((y.x-64.0)/876.0,(y.yz-512.0)/896.0); vec4 c=vec4(mat3(1.0,1.0,1.0,0.0,-0.164553,1.8814,1.4746,-0.571353,0.0)*y,1.0);
#elif defined(OES)
  vec4 c=vec4(texture(camPic,(texM*vec4(u.x,1.0-u.y,0.0,1.0)).xy).rgb,1.0);
#else
  vec4 c=texture(flatPic,u);
#ifdef BLEND2
  c=mix(c,texture(nextPic,u),nextMix);
#endif
  if(c.a>0.0) c.rgb/=c.a;
#endif
  if(hdr>0) c.rgb=tone(c.rgb,hdr); return c; }
#ifdef DOWN
uniform int dn;
#endif
#ifdef SHARP
uniform float shp, cla, sr; uniform vec2 cr;
vec3 nb(vec2 u, vec3 c){ vec4 q=fetch(u); return mix(c,q.rgb,q.a); }
vec3 sharp(vec2 u, vec3 c){
  vec3 n=nb(u+vec2(0,-px.y),c),s=nb(u+vec2(0,px.y),c),e=nb(u+vec2(px.x,0),c),w=nb(u-vec2(px.x,0),c);
  vec3 mn=min(c,min(min(n,s),min(e,w))),mx=max(c,max(max(n,s),max(e,w)));
  vec3 a=sqrt(clamp(min(mn,1.0-mx)/max(mx,1e-3),0.0,1.0)); float k=-1.0/mix(8.0,5.0,clamp(max(shp,sr),0.0,1.0)); vec3 wt=a*k;
  vec3 r=(c+(n+s+e+w)*wt)/(1.0+4.0*wt); c=mix(c,r,clamp(max(shp*1.6,sr),0.0,1.6));
  if(sr>0.0){ vec3 ne=nb(u+vec2(px.x,-px.y),c),sw=nb(u+vec2(-px.x,px.y),c),nw=nb(u-px,c),se=nb(u+px,c);
    float gx=luma(ne+2.0*e+se-nw-2.0*w-sw),gy=luma(sw+2.0*s+se-nw-2.0*n-ne); vec2 g=vec2(gx,gy); float m=length(g); vec2 t=m>1e-4?vec2(-g.y,g.x)/m:vec2(0);
    vec3 al=0.5*(nb(u+t*px*0.75,c)+nb(u-t*px*0.75,c)); c=mix(c,mix(al,c,0.55),clamp(m*2.0,0.0,1.0)*sr); }
  if(cla!=0.0){ vec3 b=vec3(0); for(int i=0;i<8;i++){ float a2=float(i)*0.7854; b+=nb(u+vec2(cos(a2),sin(a2))*cr*9.0,c)+nb(u+vec2(cos(a2+0.39),sin(a2+0.39))*cr*20.0,c); } b/=16.0; float l=luma(c); c+=(l-luma(b))*cla*0.9*(1.0-WH(abs(2.0*l-1.0))*0.6); }
  return c; }
#endif
#ifdef CHROMA
uniform vec3 keyC; uniform float klo, khi, kspill, kcurve, kchoke, kluma, kview;
vec2 cbcr(vec3 c){ return vec2(-0.1146*c.r-0.3854*c.g+0.5*c.b, 0.5*c.r-0.4542*c.g-0.0458*c.b); }
vec4 key(vec4 c){
#ifdef HDR
  float gn=gain(vec4(c.rgb,1.0)); c.rgb/=gn;  // a brightly lit screen has the same colour, only more of it
#endif
  vec2 k=cbcr(keyC),v=cbcr(c.rgb); float d=distance(v,k)*1.6; if(kluma>0.0) d=mix(d,abs(luma(c.rgb)-luma(keyC))*1.3,kluma);
  float a=clamp((d-klo*0.6)/max(0.001,(khi-klo)*0.6),0.0,1.0); a=pow(a,exp2((0.5-kcurve)*3.0)); a=clamp((a-kchoke*0.5)/(1.0-kchoke*0.5),0.0,1.0);
  float kl=length(k); if(kl>0.02){ vec2 dir=k/kl; float s=max(0.0,dot(v,dir)); float y=luma(c.rgb); vec2 v2=v-dir*s*kspill; c.rgb=clamp(vec3(y+1.5748*v2.y,y-0.1873*v2.x-0.4681*v2.y,y+1.8556*v2.x),0.0,1.0); }
#ifdef HDR
  c.rgb*=gn;
#endif
  if(kview>0.5) return vec4(vec3(a),1.0); c.a*=a; return c; }
#endif
#ifdef ADJ
uniform float adj[18]; uniform float seed, gs, oasp;
#endif
#ifdef HSL
uniform vec3 hsl[8];
#endif
#ifdef CURVE
uniform sampler2D curve;
#endif
#ifdef LUT
uniform sampler3D lut; uniform float lutMix, lutN;
#endif
// Stages that only know 0..1 see an HDR pixel scaled down until its brightest channel is SDR white, and their result is scaled back up. Below white nothing changes, above it colours and order stay.
vec3 grade(vec3 c, vec2 v){
#ifdef HDR
  float gn;
#endif
#ifdef LUT
#ifdef HDR
  gn=gain(vec4(c,1.0)); c=mix(c,texture(lut,clamp(c/gn,0.0,1.0)*(lutN-1.0)/lutN+0.5/lutN).rgb*gn,lutMix);
#else
  c=mix(c,texture(lut,clamp(c,0.0,1.0)*(lutN-1.0)/lutN+0.5/lutN).rgb,lutMix);
#endif
#endif
#ifdef ADJ
  // exp bri con sat vib tem tin hil sha whi bla gai gam lif hue fad gra vig
  c*=exp2(adj[0]*2.0); c+=adj[1]*0.35; c=(c-0.5)*(adj[2]>0.0?1.0+adj[2]*1.2:1.0+adj[2]*0.8)+0.5;
  c*=vec3(1.0+adj[5]*0.28,1.0+adj[6]*-0.12+abs(adj[5])*0.02,1.0-adj[5]*0.28); c.rb*=1.0+adj[6]*0.12;
  float l=luma(clamp(c,0.0,1.0)); float hm=smoothstep(0.45,1.0,l),sm=1.0-smoothstep(0.0,0.55,l);
  c+=c*adj[7]*0.45*hm*(adj[7]>0.0?1.0-l*0.5:1.0); c+=adj[8]*0.32*sm*(0.25+l*1.5); c+=adj[9]*0.25*l*l*l; c+=adj[10]*0.25*(1.0-l)*(1.0-l)*(1.0-l);
  c=c*(1.0+adj[11]*0.6); c+=adj[13]*0.3*(1.0-c);
#ifdef HDR
  c=max(c,lim.x); c=sign(c)*pow(abs(c),vec3(exp2(-adj[12])));
#else
  c=pow(max(c,0.0),vec3(exp2(-adj[12])));
#endif
  l=luma(c); float sat=max(max(c.r,c.g),c.b)-min(min(c.r,c.g),c.b); c=mix(vec3(l),c,max(0.0,1.0+adj[3]*(adj[3]>0.0?1.4:1.0))); c=mix(vec3(l),c,max(0.0,1.0+adj[4]*(1.0-clamp(sat,0.0,1.0))*1.2));
  if(adj[14]!=0.0){ float a=adj[14]*PI/180.0,cs=cos(a),sn=sin(a); c=mat3(0.299+0.701*cs+0.168*sn,0.299-0.299*cs-0.328*sn,0.299-0.3*cs+1.25*sn,0.587-0.587*cs+0.330*sn,0.587+0.413*cs+0.035*sn,0.587-0.588*cs-1.05*sn,0.114-0.114*cs-0.497*sn,0.114-0.114*cs+0.292*sn,0.114+0.886*cs-0.203*sn)*c; }
  c=mix(c,c*0.78+0.14,adj[15]);
#endif
#ifdef HSL
  {
#ifdef HDR
    c=clamp(c,lim.x,lim.y); gn=gain(vec4(c,1.0)); vec3 h=rgb2hsv(c/gn); float top=max(h.y,1.0);
#define SAT top
#else
    vec3 h=rgb2hsv(clamp(c,0.0,1.0));
#define SAT 1.0
#endif
    float H=h.x*360.0; float ctr[9]; ctr[0]=0.0;ctr[1]=30.0;ctr[2]=60.0;ctr[3]=120.0;ctr[4]=180.0;ctr[5]=230.0;ctr[6]=275.0;ctr[7]=315.0;ctr[8]=360.0;
    vec3 s=vec3(0); for(int i=0;i<8;i++){ if(H>=ctr[i]&&H<ctr[i+1]){ float f=smoothstep(0.0,1.0,(H-ctr[i])/(ctr[i+1]-ctr[i])); s=mix(hsl[i],hsl[(i+1)&7],f); } }
    float w=smoothstep(0.03,0.18,h.y); h.x=fract(h.x+s.x*w*0.1111); h.y=clamp(h.y*(1.0+s.y*w),0.0,SAT); vec3 r=hsv2rgb(h); float y=luma(r);
#ifdef HDR
    c=min(r+(s.z>0.0?(1.0-y):y)*s.z*w*h.y*0.7,1.0)*gn; }
#else
    c=clamp(r+(s.z>0.0?(1.0-y):y)*s.z*w*h.y*0.7,0.0,1.0); }
#endif
#endif
#ifdef CURVE
#ifdef HDR
  c=clamp(c,lim.x,lim.y); gn=gain(vec4(c,1.0)); vec3 below=min(c,0.0); c/=gn;
#endif
  c=clamp(c,0.0,1.0); c=vec3(texture(curve,vec2(c.r*0.99609375+0.001953125,0.5)).r,texture(curve,vec2(c.g*0.99609375+0.001953125,0.5)).g,texture(curve,vec2(c.b*0.99609375+0.001953125,0.5)).b);
#ifdef HDR
  c=c*gn+below;
#endif
#endif
#ifdef ADJ
  if(adj[17]!=0.0){ vec2 d=(v-0.5)*vec2(oasp,1.0)/max(oasp,1.0)*2.0; float g=smoothstep(0.35,1.45,length(d)); c=adj[17]>0.0?c*(1.0-g*adj[17]):c+(INV(1.0,c))*g*-adj[17]; }
  if(adj[16]>0.0){ float n=hash(floor(gl_FragCoord.xy/gs)+seed*vec2(17.31,9.73))-0.5; c+=n*adj[16]*0.28*(1.0-0.5*WH(luma(c))); }
#endif
  return c; }
void main(){
  vec2 u=map(uv);
#ifdef DOWN
  vec2 ax=dFdx(u),ay=dFdy(u);
#endif
  if(u.x<0.0||u.y<0.0||u.x>1.0||u.y>1.0){ o=vec4(0); return; }
#ifdef DOWN
  // Decoder pictures have no mipmaps, so average the area one output pixel covers.
  vec4 c=vec4(0); float n=float(dn); for(int j=0;j<dn;j++)for(int i=0;i<dn;i++) c+=fetch(u+ax*((float(i)+0.5)/n-0.5)+ay*((float(j)+0.5)/n-0.5)); c/=n*n;
#else
  vec4 c=fetch(u);
#endif
#ifdef SHARP
  c.rgb=sharp(u,c.rgb);
#endif
#ifdef CHROMA
  c=key(c);
#endif
#ifdef MATTE
  { float a=texture(mat0,mu).r, w=0.02+mtF*0.45, k=0.5-mtE*0.4; a=smoothstep(k-w,k+w,a); c.a*=minv==1?1.0-a:a; }
#endif
#ifdef HDR
  c.rgb=clamp(grade(c.rgb,uv),lim.x,lim.y);
#else
  c.rgb=clamp(grade(c.rgb,uv),0.0,1.0);
#endif
  c.a*=alpha; o=vec4(c.rgb*c.a,c.a); }
""")
    }

    /** Draws finished item content on the canvas with shape mask, matte and wipe. */
    val COMPOSITE = HEAD + LIB + """
uniform sampler2D tex, sdf, matte; uniform float alpha, edge; uniform int useSdf, useMatte, inv, band; uniform vec2 mc, ms, grow; uniform float mr, mf, mround, asp; uniform vec4 wipe; uniform vec2 cres; uniform int lumaM;
void main(){
  // grow: letters on the move are drawn on a larger sheet; v stays relative to the item's own box
  vec2 v=(uv-0.5)*grow+0.5,fw=max(fwidth(uv),1e-6);
  if(wipe.x>0.0&&v.x<wipe.x||wipe.y>0.0&&v.y<wipe.y||wipe.z<1.0&&v.x>wipe.z||wipe.w<1.0&&v.y>wipe.w) discard;
  vec4 c=texture(tex,uv); float m=1.0;
  if(useSdf==1){ vec2 p=v-0.5-mc; p.x*=asp; p=rot(mr)*p; p.x/=asp; p/=ms; float d;
    if(mround>0.0){ vec2 q=abs(p)*vec2(ms.x*asp,ms.y)*2.0,b=vec2(ms.x*asp,ms.y); float r=mround*min(b.x,b.y); vec2 e=q-b+r; d=-(length(max(e,0.0))+min(max(e.x,e.y),0.0)-r)*0.5; }
    else { vec2 s=clamp(p+0.5,-0.24,1.24); d=(texture(sdf,(s+0.25)/1.5).r-0.5)*0.75*min(ms.x*asp,ms.y); if(band==0) d-=length(max(abs(p)-0.74,0.0)*vec2(ms.x*asp,ms.y)); }
    float aa=max(fwidth(d),1e-4), f=mf*0.35*min(ms.x*asp,ms.y); m=smoothstep(-aa-f,aa+f,d); }
  if(inv==1) m=1.0-m;
  if(edge>0.5){ vec2 e=min(uv,1.0-uv)/fw; m*=clamp(min(e.x,e.y),0.0,1.0); }
  if(useMatte==1){ vec4 q=texture(matte,gl_FragCoord.xy/cres); m*=lumaM==1?WH(luma(q.rgb)):q.a; }
  o=c*m*alpha; }"""

    const val COPY = HEAD + "uniform sampler2D tex; uniform float alpha; void main(){ o=texture(tex,uv)*alpha; }"
    /** Final output: optional dither hides banding when going to 8 bit. */
    val OUT = HEAD + LIB + "uniform sampler2D tex; uniform float seed, dith; uniform vec4 bg; void main(){ vec4 c=texture(tex,uv); c=c+bg*(1.0-c.a); c.rgb+=(hash(gl_FragCoord.xy+seed)-0.5)/255.0*dith; o=c; }"
    const val BLUR = HEAD + "uniform sampler2D tex; uniform vec2 d; void main(){ vec4 s=texture(tex,uv)*0.1964825501511404; vec2 a=d*1.411764705882353,b=d*3.2941176470588234,c=d*5.176470588235294; s+=(texture(tex,uv+a)+texture(tex,uv-a))*0.2969069646728344; s+=(texture(tex,uv+b)+texture(tex,uv-b))*0.09447039785044732; s+=(texture(tex,uv+c)+texture(tex,uv-c))*0.010381362401148057; o=s; }"
    /** Shadow, glow and outline from the item's blurred alpha. */
    val STYLE = HEAD + "uniform sampler2D tex; uniform vec2 off; uniform vec4 col; uniform int mode; uniform float k; void main(){ float a=texture(tex,uv-off).a; if(mode==1) a=clamp(a*1.8,0.0,1.0); if(mode==2) a=smoothstep(0.02,0.16,a); a*=col.a*k; o=vec4(col.rgb*a,a); }"

    val BLEND = HEAD + LIB + """
uniform sampler2D dst, top; uniform int mode;
float sl(float b,float s){ return s<0.5?2.0*b*s+b*b*(1.0-2.0*s):sqrt(b)*(2.0*s-1.0)+2.0*b*(1.0-s); }
float cd(float b,float s){ return s>=1.0?1.0:min(1.0,b/(1.0-s)); }
float cb(float b,float s){ return s<=0.0?0.0:1.0-min(1.0,(1.0-b)/s); }
float vl(float b,float s){ return s<0.5?cb(b,2.0*s):cd(b,2.0*s-1.0); }
float rf(float b,float s){ return s>=1.0?1.0:min(1.0,b*b/(1.0-s)); }
vec3 setl(vec3 c,float l){ c+=l-luma(c); float n=min(c.r,min(c.g,c.b)),x=max(c.r,max(c.g,c.b)); l=luma(c); if(n<0.0) c=l+(c-l)*l/(l-n+1e-5); if(x>1.0) c=l+(c-l)*(1.0-l)/(x-l+1e-5); return c; }
float satv(vec3 c){ return max(c.r,max(c.g,c.b))-min(c.r,min(c.g,c.b)); }
vec3 sets(vec3 c,float s){ float n=min(c.r,min(c.g,c.b)),x=max(c.r,max(c.g,c.b)); return x>n?(c-n)*s/(x-n):vec3(0); }
#define E(f) vec3(f(b.r,s.r),f(b.g,s.g),f(b.b,s.b))
vec3 bl(vec3 b,vec3 s){
  if(mode==1) return b*s; if(mode==2) return min(b,s); if(mode==3) return E(cb); if(mode==4) return max(b+s-1.0,0.0); if(mode==5) return max(b,s); if(mode==6) return b+s-b*s; if(mode==7) return (b+s)*0.5; if(mode==8||mode==10) return min(b+s,1.0); if(mode==9) return E(cd);
  if(mode==11) return mix(2.0*b*s,1.0-2.0*(1.0-b)*(1.0-s),step(0.5,b)); if(mode==12) return E(sl); if(mode==13) return mix(2.0*b*s,1.0-2.0*(1.0-b)*(1.0-s),step(0.5,s)); if(mode==14) return E(vl); if(mode==15) return clamp(b+2.0*s-1.0,0.0,1.0);
  if(mode==16) return mix(min(b,2.0*s),max(b,2.0*s-1.0),step(0.5,s)); if(mode==17) return step(0.5,E(vl)); if(mode==18) return abs(b-s); if(mode==19) return b+s-2.0*b*s; if(mode==20) return max(b-s,0.0); if(mode==21) return min(b,s)-max(b,s)+1.0;
  if(mode==22) return 1.0-abs(1.0-b-s); if(mode==23) return E(rf); if(mode==24) return vec3(rf(s.r,b.r),rf(s.g,b.g),rf(s.b,b.b)); if(mode==25) return min(b/max(s,1e-3),1.0);
  if(mode==26) return setl(sets(s,satv(b)),luma(b)); if(mode==27) return setl(sets(b,satv(s)),luma(b)); if(mode==28) return setl(s,luma(b)); if(mode==29) return setl(b,luma(s)); return s; }
#ifdef HDR
// Modes that darken work on the real values, with a top layer that counts as white at most; modes that add light do so up to SDR white. The rest see both pictures scaled down to 0..1 and give the result back at the backdrop's brightness.
vec3 hbl(vec3 b,vec3 s){ vec3 y=clamp(s,0.0,1.0); if(mode==0) return s;
  if(mode==1) return b*min(s,1.0); if(mode==2) return min(b,s); if(mode==4||mode==20) return max(mode==4?b+y-1.0:b-y,min(b,0.0)); if(mode==5) return max(b,s); if(mode==7) return (b+s)*0.5;
  if(mode==6||mode==8||mode==10){ vec3 r=mode==6?scr(b,y):lit(b,y); return mix(r,max(r,s),step(1.0,s)); }
  if(mode==9) return max(b,bl(clamp(b,0.0,1.0),y));
  float gb=gain(vec4(b,1.0)),gs=gain(vec4(s,1.0)); return clamp(bl(clamp(b/gb,0.0,1.0),clamp(s/gs,0.0,1.0)),0.0,1.0)*(mode==29?gs:gb); }
#else
vec3 hbl(vec3 b,vec3 s){ return clamp(bl(b,s),0.0,1.0); }
#endif
void main(){ vec4 d=texture(dst,uv),t=texture(top,uv); if(t.a<=0.0){ o=d; return; } vec3 b=d.a>0.0?d.rgb/d.a:vec3(0),s=t.rgb/t.a; vec3 r=mix(s,hbl(b,s),d.a); o=vec4(r*t.a+d.rgb*(1.0-t.a),t.a+d.a*(1.0-t.a)); }"""

    /** A photo with its own colour space, once, into what every other pass expects. gm is the brightening map of an Ultra HDR photo (gmode 1 colour, 2 one channel). */
    const val STILL = HEAD + LIB + COLOR + """
uniform sampler2D tex, gm; uniform int hdr, gmode; uniform vec3 gmin, gmax, ggam, eps, epsH; uniform float gw;
void main(){ vec4 c=texture(tex,uv); if(c.a>0.0) c.rgb/=c.a;
#ifdef HDR
  if(gmode>0){ vec3 g=pow(gmode==2?texture(gm,uv).rrr:texture(gm,uv).rgb,1.0/ggam); vec3 l=(dec(c.rgb)+eps)*exp2(mix(gmin,gmax,g)*gw)-epsH; c.rgb=enc(hdr==4?P3TO709*l:hdr==3?TO709*l:l); } else
#endif
  if(hdr>0) c.rgb=tone(c.rgb,hdr);
  o=vec4(c.rgb*c.a,c.a); }"""
    /** Working signal to HLG (to 1) or PQ (to 2) in BT.2020. HLG ends at 1000 nits, so a brighter project is rolled off there. */
    const val CODE = HEAD + LIB + COLOR + """
uniform sampler2D tex; uniform int to; uniform float seed, dith, skew;
// Some encoders multiply every Y, Cb and Cr number with a constant when they convert a surface. Dividing by it first makes the file exact.
vec3 undo(vec3 c){ float y=dot(c,vec3(0.2627,0.6780,0.0593)); vec3 n=(vec3(y*876.0+64.0,(c.b-y)/1.8814*896.0+512.0,(c.r-y)/1.4746*896.0+512.0)/skew-vec3(64.0,512.0,512.0))/vec3(876.0,896.0,896.0); return vec3(n.x+1.4746*n.z,n.x-0.164553*n.y-0.571353*n.z,n.x+1.8814*n.y); }
vec3 code(vec3 c){ vec3 l=max(TO2020*dec(c),0.0)*203.0; if(to==2) return pq(l);
  float m=max(l.r,max(l.g,l.b)); l*=roll(m,max(pk,1000.0),1000.0)/max(m,1e-4)*0.001; l*=pow(max(dot(l,Y2020),1e-7),-0.16666667); return mix(sqrt(3.0*l),0.17883277*log(max(12.0*l-0.28466892,1e-4))+0.55991073,step(0.08333333,l)); }
void main(){ vec3 c=code(texture(tex,uv).rgb); if(skew!=1.0) c=undo(c); o=vec4(c+(hash(gl_FragCoord.xy+seed)-0.5)/1023.0*dith,1.0); }"""
    /** A coded frame as P010 bytes in one RGBA8 picture half as wide and half again as high: luma rows, then rows of Cb Cr pairs. Chroma sits on the left luma column. */
    const val PACK = HEAD + LIB + """
uniform sampler2D tex; uniform float seed, dith;
vec3 P(int x,int y){ return texelFetch(tex,clamp(ivec2(x,y),ivec2(0),textureSize(tex,0)-1),0).rgb; }
const vec3 K=vec3(0.2627,0.6780,0.0593);
vec4 two(vec2 v){ v=clamp(floor(v+0.5+(vec2(hash(gl_FragCoord.xy+seed),hash(gl_FragCoord.yx+seed+7.0))-0.5)*dith),4.0,1019.0); vec2 h=floor(v*0.25),l=(v-h*4.0)*64.0; return vec4(l.x,h.x,l.y,h.y)/255.0; }
void main(){ ivec2 g=ivec2(gl_FragCoord.xy); int h=textureSize(tex,0).y,x=g.x*2;
  if(g.y<h){ o=two(vec2(dot(P(x,g.y),K),dot(P(x+1,g.y),K))*876.0+64.0); return; }
  int y=(g.y-h)*2; vec3 c=(P(x-1,y)+2.0*P(x,y)+P(x+1,y)+P(x-1,y+1)+2.0*P(x,y+1)+P(x+1,y+1))*0.125; float l=dot(c,K); o=two(vec2((c.b-l)/1.8814,(c.r-l)/1.4746)*896.0+512.0); }"""
    /** Shrinks a frame eightfold each way to its brightest light (r) and mean light (g) in nits; b is how much of the block was picture. */
    const val METER = HEAD + LIB + COLOR + """
uniform sampler2D tex; uniform int first;
void main(){ ivec2 z=textureSize(tex,0),a=ivec2(gl_FragCoord.xy)*8; float top=0.0,sum=0.0,n=0.0;
  for(int j=0;j<8;j++)for(int i=0;i<8;i++){ ivec2 q=a+ivec2(i,j); if(q.x>=z.x||q.y>=z.y) continue; vec3 c=texelFetch(tex,q,0).rgb; if(first==1){ c=max(TO2020*dec(c),0.0)*203.0; float m=min(max(c.r,max(c.g,c.b)),10000.0); c=vec3(m,m,1.0); } top=max(top,c.r); sum+=c.g*c.b; n+=c.b; }
  o=vec4(top,sum/max(n,1e-4),n/64.0,1.0); }"""
    /** The same shader for the HDR pipeline. */
    fun hdr(src: String) = src.replaceFirst("#version 300 es\n", "#version 300 es\n#define HDR\n")

    /** Blend mode keys in shader order; the position is the mode number. */
    val blendModes: List<Pair<String, String>> = listOf("normal" to "Normal", "multiply" to "Multiply", "darken" to "Darken", "colorburn" to "Color burn", "linearburn" to "Linear burn", "lighten" to "Lighten", "screen" to "Screen", "average" to "Average",
        "lineardodge" to "Linear dodge", "colordodge" to "Color dodge", "add" to "Add", "overlay" to "Overlay", "softlight" to "Soft light", "hardlight" to "Hard light", "vividlight" to "Vivid light", "linearlight" to "Linear light", "pinlight" to "Pin light", "hardmix" to "Hard mix",
        "difference" to "Difference", "exclusion" to "Exclusion", "subtract" to "Subtract", "phoenix" to "Phoenix", "negation" to "Negation", "reflect" to "Reflect", "glow" to "Glow", "divide" to "Divide", "hue" to "Hue", "saturation" to "Saturation", "color" to "Color", "luminosity" to "Luminosity")

    /** Coarse-to-fine Lucas-Kanade flow, one level per draw. Output rg = flow in uv units. */
    val FLOW = HEAD + LIB + """
uniform sampler2D a, b, prev; uniform vec2 px; uniform int first;
void main(){ vec2 f=first==1?vec2(0):texture(prev,uv).rg*2.0-1.0; f*=0.25;
  for(int it=0;it<4;it++){ float xx=0.0,xy=0.0,yy=0.0,xt=0.0,yt=0.0;
    for(int j=-2;j<=2;j++)for(int i=-2;i<=2;i++){ vec2 p=uv+vec2(i,j)*px*1.5; float gx=(luma(texture(a,p+vec2(px.x,0)).rgb)-luma(texture(a,p-vec2(px.x,0)).rgb))*0.5,gy=(luma(texture(a,p+vec2(0,px.y)).rgb)-luma(texture(a,p-vec2(0,px.y)).rgb))*0.5,d=luma(texture(a,p).rgb)-luma(texture(b,p+f).rgb); xx+=gx*gx;xy+=gx*gy;yy+=gy*gy;xt+=gx*d;yt+=gy*d; }
    float det=(xx+2e-4)*(yy+2e-4)-xy*xy; vec2 s=vec2((yy+2e-4)*xt-xy*yt,(xx+2e-4)*yt-xy*xt)/det; f+=clamp(s,-3.0,3.0)*px; }
  o=vec4(clamp(f*4.0,-1.0,1.0)*0.5+0.5,0.0,1.0); }"""
    val WARP = HEAD + LIB + """
uniform sampler2D a, b, fl, fb2; uniform float k;
void main(){ vec2 f=(texture(fl,uv).rg*2.0-1.0)*0.25,g=(texture(fb2,uv).rg*2.0-1.0)*0.25; vec4 x=texture(a,uv-f*k),y=texture(b,uv-g*(1.0-k)); vec2 r=(texture(fb2,uv+f).rg*2.0-1.0)*0.25; float bad=smoothstep(0.01,0.04,length(f+r)); vec4 plain=mix(texture(a,uv),texture(b,uv),k); o=mix(mix(x,y,k),plain,bad); }"""
}
