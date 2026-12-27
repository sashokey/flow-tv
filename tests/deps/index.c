#include <assert.h>
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#define AV_TIME_BASE_Q 1000000
#define FFMAX(x,y) ((x)>(y)?(x):(y))
#define FFABS(x) ((x)<0?-(x):(x))
typedef struct {int64_t timestamp,pos,size;} AVIndexEntry;
typedef struct {int time_base,nb_index_entries;AVIndexEntry *index_entries;} AVStream;
typedef AVStream FFStream;
typedef struct {unsigned nb_streams;AVStream **streams;} AVFormatContext;
#define ffstream(s) (s)
static int calls;
static int fails;
static inline void* av_malloc_array(size_t n,size_t size){return fails?NULL:malloc(n*size);}
#define av_free free
static int64_t av_rescale_q(int64_t t,int base,int unit){calls++;return t*unit/base;}
static uint64_t original(AVFormatContext *s,uint64_t time_tolerance){
 int64_t skip=0,pos_delta=0;
#include "original.inc"
 return ((uint64_t)skip<<32)|(uint64_t)pos_delta;
}
static uint64_t changed(AVFormatContext *s,uint64_t time_tolerance){
 int64_t skip=0,pos_delta=0;
#include "fast.inc"
 return ((uint64_t)skip<<32)|(uint64_t)pos_delta;
}
int main(void){
 AVStream tracks[12],*streams[12];
 AVIndexEntry entries[12][100];
 for(unsigned i=0;i<12;i++)streams[i]=&tracks[i];
 for(int round=0;round<500;round++){
  AVFormatContext ctx={(unsigned)(round%13),streams};
  int count=0;
  for(unsigned i=0;i<ctx.nb_streams;i++){
   tracks[i]=(AVStream){1+rand()%90000,rand()%101,entries[i]};
   count+=tracks[i].nb_index_entries;
   for(int j=0;j<tracks[i].nb_index_entries;j++)
    entries[i][j]=(AVIndexEntry){(int64_t)j*1800-7000+rand()%3000,rand()%22000000,rand()%12000000};
  }
  uint64_t tol=(round%2)?1000000:0;
  uint64_t reference=original(&ctx,tol);
  for(fails=0;fails<=1;fails++){
   calls=0;
   assert(reference==changed(&ctx,tol));
   if(!fails&&ctx.nb_streams>1)assert(calls<=count);
  }
 }
 puts("1000 cases passed");
}
