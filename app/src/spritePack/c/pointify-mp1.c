/* Pointify engineering prototype. Uses the published mini-pixel-art fixed m-p1 architecture.
 * No dynamic ONNX graph execution, native dependencies, or bundled weights. */
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "model-layout.h"

enum { D=192, N=269, P=256, T=12, H=4, Q=48, MAX_W=768*192, F=4*P };
typedef struct { int n1w,n1b,qw,qb,pw,pb,n2w,n2b,w1,b1,w2,b2; } Block;
#define B(i) {W_blocks_##i##_norm1_weight,W_blocks_##i##_norm1_bias,W_blocks_##i##_qkv_weight,W_blocks_##i##_qkv_bias,W_blocks_##i##_proj_weight,W_blocks_##i##_proj_bias,W_blocks_##i##_norm2_weight,W_blocks_##i##_norm2_bias,W_blocks_##i##_fc1_weight,W_blocks_##i##_fc1_bias,W_blocks_##i##_fc2_weight,W_blocks_##i##_fc2_bias}
static const Block layout[8]={B(0),B(1),B(2),B(3),B(4),B(5),B(6),B(7)};

typedef struct {
    float x[N*D], n[N*D], qkv[N*D*3], in[N*D*4], mid[N*D], w[MAX_W], bias[D*4];
} Work;

static void own(float *out, const uint8_t *data, int at, int count) {
    memcpy(out, data+at, count*sizeof(float));
}
static void norm(float *restrict out, const float *restrict in, int rows, const uint8_t *data,int wo,int bo) {
    float gain[D],bias[D]; own(gain,data,wo,D); own(bias,data,bo,D);
    for(int r=0;r<rows;r++,out+=D,in+=D) {
        float mean=0.f,var=0.f;
        for(int i=0;i<D;i++) mean+=in[i];
        mean/=D;
        for(int i=0;i<D;i++){ float d=in[i]-mean; var+=d*d; }
        float scale=1.f/sqrtf(var/D+1e-5f);
        for(int i=0;i<D;i++) out[i]=(in[i]-mean)*scale*gain[i]+bias[i];
    }
}
static void linear(Work *work,float *restrict out,const float *restrict input,int rows,int k,int m,
                   const uint8_t *data,int wo,int bo,int transposed,int residual,int relu) {
    own(work->w,data,wo,k*m); own(work->bias,data,bo,m);
    if(transposed) {
        for(int r=0;r<rows;r++) for(int j=0;j<m;j++) {
            float s=0.f;
            for(int i=0;i<k;i++) s+=input[r*k+i]*work->w[j*k+i];
            out[r*m+j]=s+work->bias[j];
        }
        return;
    }
    for(int r=0;r<rows;r++) {
        const float *where=input+r*k;
        for(int j=0;j<m;j+=32) {
            float sums[32]={0};
            int end=m-j<32?m-j:32;
            for(int i=0;i<k;i++) {
                const float *weights=work->w+i*m+j;
                const float a=where[i];
                for(int v=0;v<end;v++) sums[v]+=a*weights[v];
            }
            for(int v=0;v<end;v++) {
                float f=sums[v]+work->bias[j+v];
                if(relu && f<0.f)f=0.f;
                if(residual) out[r*m+j+v]+=f; else out[r*m+j+v]=f;
            }
        }
    }
}
static void attention(float *restrict out,const float *restrict qkv) {
    const float scale=1.f/sqrtf((float)Q);
    for(int h=0;h<H;h++) for(int r=0;r<N;r++) {
        float logits[N], maximum=-INFINITY,total=0.f;
        const float *q=qkv+r*3*D+h*Q;
        float *y=out+r*D+h*Q;
        for(int s=0;s<N;s++) {
            const float *k=qkv+s*3*D+D+h*Q;
            float dot=0.f;
            for(int v=0;v<Q;v++) dot+=q[v]*k[v];
            logits[s]=dot*scale;
            maximum=fmaxf(maximum,logits[s]);
        }
        for(int s=0;s<N;s++) { logits[s]=expf(logits[s]-maximum); total+=logits[s]; }
        memset(y,0,Q*sizeof(float));
        for(int s=0;s<N;s++) {
            const float *vals=qkv+s*3*D+2*D+h*Q;
            const float a=logits[s]/total;
            for(int v=0;v<Q;v++) y[v]+=a*vals[v];
        }
    }
}
static void add(float *y,const uint8_t *b,int offset,int count) {
    // Tensor protobuf raw_data need not start on a native alignment boundary.
    for(int n=0;n<count;n++) { float p; memcpy(&p,b+offset+n*sizeof p,sizeof p); y[n]+=p; }
}
static void branch(Work *work,const uint8_t *model,const float *input,float t,const int32_t *ids,float *out) {
    float sincos[D],time[D],txt[T*64],pixels[P*4];
    for(int i=0;i<D/2;i++) {
        float a=t*1000.f*expf(-logf(10000.f)*i/(D/2));
        sincos[i]=sinf(a); sincos[D/2+i]=cosf(a);
    }
    linear(work,time,sincos,1,D,D,model,W_time_mlp_0_0_weight,W_time_mlp_0_0_bias,1,0,0);
    for(int i=0;i<D;i++) time[i]*=1.f/(1.f+expf(-time[i]));
    linear(work,work->x,time,1,D,D,model,W_time_mlp_0_2_weight,W_time_mlp_0_2_bias,1,0,0);
    for(int i=0;i<T;i++) own(txt+i*64,model,W_text_emb_weight+ids[i]*64*sizeof(float),64);
    linear(work,work->x+D,txt,T,64,D,model,W_text_proj_weight,W_text_proj_bias,0,0,0);
    add(work->x+D,model,W_text_pos,T*D);
    for(int n=0;n<P;n++) for(int c=0;c<4;c++) pixels[n*4+c]=input[c*P+n];
    linear(work,work->x+(T+1)*D,pixels,P,4,D,model,W_pix_in_weight,W_pix_in_bias,0,0,0);
    add(work->x+(T+1)*D,model,W_pix_pos,P*D);
    for(int i=0;i<8;i++) {
        Block b=layout[i];
        norm(work->n,work->x,N,model,b.n1w,b.n1b);
        linear(work,work->qkv,work->n,N,D,3*D,model,b.qw,b.qb,0,0,0);
        attention(work->mid,work->qkv);
        linear(work,work->x,work->mid,N,D,D,model,b.pw,b.pb,0,1,0);
        norm(work->n,work->x,N,model,b.n2w,b.n2b);
        linear(work,work->in,work->n,N,D,4*D,model,b.w1,b.b1,0,0,1);
        linear(work,work->x,work->in,N,4*D,D,model,b.w2,b.b2,0,1,0);
    }
    norm(work->n,work->x+(T+1)*D,P,model,W_norm_out_weight,W_norm_out_bias);
    linear(work,pixels,work->n,P,D,4,model,W_pix_out_weight,W_pix_out_bias,0,0,0);
    for(int n=0;n<P;n++) for(int c=0;c<4;c++) out[c*P+n]=pixels[n*4+c];
}
__attribute__((visibility("default")))
int pointify_mp1_predict(const uint8_t *model,size_t size,const float *z,float time,const int32_t *Ids,float *out) {
    if(!model || size!=17670779 || !z || !Ids || !out || !isfinite(time) || time<0 || time>1) return -1;
    for(int i=0;i<2*T;i++) if(Ids[i]<0 || Ids[i]>=10947) return -1;
    Work *w=malloc(sizeof *w);
    if (!w) return -2;
    for(int k=0;k<2;k++) branch(w,model,z,time,Ids+k*T,out+k*F);
    free(w);
    return 0;
}

#if defined(__ANDROID__)
#include <jni.h>
JNIEXPORT jint JNICALL
Java_com_alroy_pointify_designer_SpriteNative_predict(
    JNIEnv *env, jobject receiver, jobject weights, jfloatArray input, jfloat time,
    jintArray captions, jfloatArray output
) {
    (void)receiver;
    if(!weights || !input || !captions || !output) return -1;
    if((*env)->GetArrayLength(env,input)!=F || (*env)->GetArrayLength(env,captions)!=2*T ||
       (*env)->GetArrayLength(env,output)!=2*F) return -1;
    const uint8_t *bytes=(*env)->GetDirectBufferAddress(env,weights);
    jlong length=(*env)->GetDirectBufferCapacity(env,weights);
    if(!bytes || length!=17670779) return -1;
    float z[F],out[2*F];
    int32_t ids[2*T];
    (*env)->GetFloatArrayRegion(env,input,0,F,z);
    (*env)->GetIntArrayRegion(env,captions,0,2*T,ids);
    if((*env)->ExceptionCheck(env)) return -1;
    int result=pointify_mp1_predict(bytes,(size_t)length,z,time,ids,out);
    if(!result) (*env)->SetFloatArrayRegion(env,output,0,2*F,out);
    return result;
}
#endif
