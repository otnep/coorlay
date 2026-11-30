#include <jni.h>
#include <stdint.h>
#include <speex/speex_echo.h>
#define FN(n) Java_com_coorlay_media_NativeCallAec_##n
JNIEXPORT jlong JNICALL FN(create)(JNIEnv *env,jclass cls) {
 (void)env;(void)cls;
 SpeexEchoState *s=speex_echo_state_init(320,4096);int rate=16000;
 if(s)speex_echo_ctl(s,SPEEX_ECHO_SET_SAMPLING_RATE,&rate);
 return (jlong)(intptr_t)s;
}
JNIEXPORT void JNICALL FN(destroy)(JNIEnv *env,jclass cls,jlong h) {
 (void)env;(void)cls;if(h)speex_echo_state_destroy((SpeexEchoState*)(intptr_t)h);
}
JNIEXPORT jint JNICALL FN(process)(JNIEnv *env,jclass cls,jlong h,jbyteArray mic,jbyteArray ref,jbyteArray dst) {
 (void)cls;
 if(!h||!mic||!ref||!dst)return -1;
 if((*env)->GetArrayLength(env,mic)!=640||(*env)->GetArrayLength(env,ref)!=640||(*env)->GetArrayLength(env,dst)!=640)return -2;
 jbyte a[640],b[640],c[640];spx_int16_t m[320],r[320],o[320];
 (*env)->GetByteArrayRegion(env,mic,0,640,a);if((*env)->ExceptionCheck(env))return -3;
 (*env)->GetByteArrayRegion(env,ref,0,640,b);if((*env)->ExceptionCheck(env))return -3;
 for(int i=0;i<320;i++){m[i]=(uint8_t)a[2*i]|((uint16_t)(uint8_t)a[2*i+1]<<8);r[i]=(uint8_t)b[2*i]|((uint16_t)(uint8_t)b[2*i+1]<<8);}
 speex_echo_cancellation((SpeexEchoState*)(intptr_t)h,m,r,o);
 for(int i=0;i<320;i++){c[2*i]=(jbyte)o[i];c[2*i+1]=(jbyte)((uint16_t)o[i]>>8);}
 (*env)->SetByteArrayRegion(env,dst,0,640,c);return 0;
}
