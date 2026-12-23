#include "dsp.h"
#include "gif.h"
#include <cstdio>
#include <chrono>
#include <cassert>
using namespace vk;
int main(){ using C=std::chrono::steady_clock; int n=48000*4; std::vector<float> b(n*2); 
 auto fill=[&](float f){for(int i=0;i<n;i++) b[2*i]=b[2*i+1]=0.3f*std::sin(2*kPi*f*i/48000);};
 auto rms=[&](int from){double s=0;for(int i=from;i<n;i++) s+=b[2*i]*b[2*i];return std::sqrt(s/(n-from));};
 Chain c; float p[PCOUNT]={0}; p[GAIN_L]=p[GAIN_R]=1; c.configure(p); fill(440); double r0=rms(0); c.process(b.data(),n); printf("identity %.4f vs %.4f\n",r0,rms(0));
 p[HUM_HZ]=50;p[HUM_AMT]=1;Chain h;h.configure(p);fill(50);h.process(b.data(),n);printf("50Hz hum residual %.5f\n",rms(48000)); fill(700);h.process(b.data(),n);printf("700Hz kept %.4f\n",rms(48000));
 p[HUM_HZ]=0; p[EQ0+5]=12; Chain e; e.configure(p); fill(1000); e.process(b.data(),n); printf("1k +12dB gain x%.2f\n",rms(48000)/r0); p[EQ0+5]=0;
 p[NR]=1; Chain d; d.configure(p); srand(1); for(auto&v:b) v=0.05f*(rand()/(float)RAND_MAX*2-1); double nb=rms(48000); auto t0=C::now(); d.process(b.data(),n); auto ms=std::chrono::duration<double,std::milli>(C::now()-t0).count(); printf("noise %.4f -> %.4f, 4s in %.0f ms\n",nb,rms(48000),ms); p[NR]=0;
 for(int i=RING_HZ;i<=SP_SPREAD;i++) p[i]=0.5f; p[RING_HZ]=30;p[ECHO_MS]=200;p[REV_PRE]=20;p[COMB_HZ]=120;p[TREM_RATE]=5;p[STUT_RATE]=6;p[CHORUS_RATE]=1;p[FLANGE_RATE]=.3;p[SP_ON]=1;p[SP_AZ]=90;Chain a;a.configure(p);fill(300);t0=C::now();a.process(b.data(),n);ms=std::chrono::duration<double,std::milli>(C::now()-t0).count();double pk=0;for(float v:b){assert(std::isfinite(v));pk=std::max(pk,(double)std::fabs(v));}printf("all fx peak %.2f, 4s in %.0f ms\n",pk,ms);
 // split: centre tone + side tone
 VocalSplit s; std::vector<float> in(n*2),v(n*2),m(n*2); for(int i=0;i<n;i++){float a1=0.3f*std::sin(2*kPi*600*i/48000),b1=0.3f*std::sin(2*kPi*1500*i/48000);in[2*i]=a1+b1;in[2*i+1]=a1-b1;} s.process(in.data(),n,v.data(),m.data()); auto tone=[&](std::vector<float>&x,float f){double c=0,q=0;int k=0;for(int i=48000;i<n;i++,k++){c+=x[2*i]*std::cos(2*kPi*f*i/48000);q+=x[2*i]*std::sin(2*kPi*f*i/48000);}return 2*std::sqrt(c*c+q*q)/k;}; printf("split voc 600=%.3f 1500=%.3f | mus 600=%.3f 1500=%.3f\n",tone(v,600),tone(v,1500),tone(m,600),tone(m,1500));
 // beats at 120 bpm
 int sr=22050; std::vector<float> clk(sr*20); for(int k=0;k<40;k++) for(int i=0;i<800;i++) clk[k*sr/2+i]=(rand()/(float)RAND_MAX-.5f)*std::exp(-i/150.f); float bpm; auto bt=detectBeats(clk.data(),clk.size(),sr,0.5,&bpm); printf("bpm %.1f beats %zu first %.3f %.3f\n",bpm,bt.size(),bt[0],bt[1]);
 // motion
 int w=320,hh=180; std::vector<uint8_t> A(w*hh),B(w*hh); auto tex=[](float x,float y){return 128+50*std::sin(x*.21f+std::sin(y*.13f)*2)+45*std::sin(y*.27f+std::cos(x*.11f)*3);}; float sa=1.03f*std::cos(.03f),sb=1.03f*std::sin(.03f); for(int y=0;y<hh;y++)for(int x=0;x<w;x++){A[y*w+x]=tex(x,y); float u=x-4.5f,q=y+3.2f,dd=sa*sa+sb*sb; B[y*w+x]=tex((sa*u+sb*q)/dd,(-sb*u+sa*q)/dd);} float bx[4]={0,0,320,180},o[5]; t0=C::now(); bool ok=motion(A.data(),B.data(),w,hh,bx,o); ms=std::chrono::duration<double,std::milli>(C::now()-t0).count(); printf("motion ok=%d a=%.4f(%.4f) b=%.4f(%.4f) t=%.2f,%.2f conf %.2f %.1f ms\n",ok,o[0],sa,o[1],sb,o[2],o[3],o[4],ms);
 Gif g(".host/t.gif",200,120,false); std::vector<uint32_t> px(200*120); for(int f=0;f<10;f++){for(int y=0;y<120;y++)for(int x=0;x<200;x++) px[y*200+x]=0xff000000|((x+f*8)&255)<<16|(y*2)<<8|(f*25);g.add(px.data(),5);} printf("gif %d\n",g.finish()); }
