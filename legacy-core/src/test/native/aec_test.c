#include <speex/speex_echo.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define N 320
#define RATE 16000
static uint32_t rnd=913;
static float noise(void) { rnd=1664525*rnd+1013904223; return ((int32_t)rnd)/(float)INT32_MAX; }
int main(int argc,char **argv) {
 int bypass=argc>1 && strcmp(argv[1],"bypass")==0;
 int delay=argc>1 && !bypass ? atoi(argv[1]) : 240;
 SpeexEchoState *s=speex_echo_state_init(N,4096); int rate=RATE;
 speex_echo_ctl(s,SPEEX_ECHO_SET_SAMPLING_RATE,&rate);
 short history[RATE*2]={0},far[N],mic[N],out[N],near[N];
 float f=0,n=0; double ein=0,eout=0,dot=0,nn=0,oo=0,nearerr=0,nearpow=0,nearout=0,neardot=0;
 for(int frame=0;frame<1000;frame++) {
  for(int i=0;i<N;i++) {
   int pos=(frame*N+i)%(RATE*2);
   f=.65f*f+.35f*noise(); n=.6f*n+.4f*noise();
   far[i]=frame<750?(short)(f*10000):0;
   history[pos]=far[i];
   near[i]=frame>=500?(short)(n*8000):0;
   int a=(pos+RATE*2-delay)%(RATE*2),b=(pos+RATE*2-delay-860)%(RATE*2);
   mic[i]=(short)(.55f*history[a]+.2f*history[b]+near[i]);
  }
  if(bypass)memcpy(out,mic,sizeof(out));else speex_echo_cancellation(s,mic,far,out);
  for(int i=0;i<N;i++) {
   if(frame>=350&&frame<500){ein+=(double)mic[i]*mic[i];eout+=(double)out[i]*out[i];}
   if(frame>=550&&frame<700){dot+=(double)out[i]*near[i];nn+=(double)near[i]*near[i];oo+=(double)out[i]*out[i];}
   if(frame>=850){double e=out[i]-near[i];nearerr+=e*e;nearpow+=(double)near[i]*near[i];nearout+=(double)out[i]*out[i];neardot+=(double)out[i]*near[i];}
  }
 }
 double erle=10*log10((ein+1)/(eout+1)),corr=dot/sqrt(nn*oo),err=nearerr/nearpow;
 printf("echo reduction=%.2f dB; double-talk correlation=%.4f; near-only relative error=%.6f\n",erle,corr,err);
 speex_echo_state_destroy(s);
 double nearcorr=neardot/sqrt(nearpow*nearout),gain=sqrt(nearout/nearpow);
 printf("near-only correlation=%.4f gain=%.4f\n",nearcorr,gain);
 /* Speex applies a DC/high-pass filter, so bitwise/raw squared error is not the speech-preservation metric. */
 return erle>12 && corr>.8 && nearcorr>.9 && gain>.7 && gain<1.3 ? 0:1;
}
