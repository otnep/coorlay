package com.coorlay.media;
import java.util.Random;
import kotlin.Unit;
public class AecIntegration {
 public static void main(String[] args) {
  SoftwareCallAec a=new SoftwareCallAec(s->{System.out.println(s);return Unit.INSTANCE;});
  Object token=new Object();a.begin(token);
  Random random=new Random(913);short[] history=new short[32000];double smooth=0,input=0,output=0;
  for(int frame=0;frame<600;frame++) {
   byte[] far=new byte[640],mic=new byte[640];
   for(int i=0;i<320;i++) {
    int pos=(frame*320+i)%32000;smooth=.65*smooth+.35*(random.nextDouble()*2-1);
    short f=(short)(smooth*10000);history[pos]=f;
    short m=(short)(.55*history[(pos+32000-1280)%32000]+.2*history[(pos+32000-2140)%32000]);
    far[2*i]=(byte)f;far[2*i+1]=(byte)(f>>8);mic[2*i]=(byte)m;mic[2*i+1]=(byte)(m>>8);
    if(frame>=400)input+=(double)m*m;
   }
   long t=1_000_000_000L+(frame+1)*20_000_000L;
   a.append(token,far,0,640);a.position(token,(frame+1)*320L,true,t);a.process(mic,t);
   if(frame>=400)for(int i=0;i<320;i++){short o=(short)((mic[2*i]&255)|(mic[2*i+1]<<8));output+=(double)o*o;}
  }
  a.end(token);a.close();
  double erle=10*Math.log10((input+1)/(output+1));System.out.println("FULL Kotlin/JNI/reference path echo reduction="+erle+" dB");
  if(erle<12)throw new AssertionError("Insufficient cancellation");
 }
}
