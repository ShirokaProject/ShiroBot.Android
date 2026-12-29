#define _GNU_SOURCE
#include <ucontext.h>
#include <errno.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <stdio.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>
#include <dlfcn.h>
#include <stdlib.h>

static void report(int sig,siginfo_t *info,void *ctx){
 if(info->si_syscall==SYS_get_mempolicy){((ucontext_t*)ctx)->uc_mcontext.regs[0]=-ENOSYS;return;}
 dprintf(2,"Unsupported syscall %d\n",info->si_syscall);
 _exit(159);
}

int gethostname(char *name,size_t len){
 if(!name||len==0)return 0;
 const char *dev=getenv("SHIROBOT_DEVICE_NAME");
 if(dev&&dev[0]){
  size_t n=strlen(dev);
  if(n>=len)n=len-1;
  memcpy(name,dev,n);
  name[n]='\0';
  return 0;
 }
 struct utsname u;
 if(syscall(SYS_uname,&u)<0)return -1;
 size_t n=strnlen(u.nodename,sizeof(u.nodename));
 if(n>=len)n=len-1;
 memcpy(name,u.nodename,n);
 name[n]='\0';
 return 0;
}

int uname(struct utsname *u){
 int rc=(int)syscall(SYS_uname,u);
 if(rc==0&&u){
  const char *dev=getenv("SHIROBOT_DEVICE_NAME");
  if(dev&&dev[0]){
   size_t n=strlen(dev);
   if(n>=sizeof(u->nodename))n=sizeof(u->nodename)-1;
   memcpy(u->nodename,dev,n);
   u->nodename[n]='\0';
  }
 }
 return rc;
}

typedef int (*entry)(int,const char **,const char *,const char *,const char *);
int main(int argc,char **argv){
 struct sigaction sa={.sa_sigaction=report,.sa_flags=SA_SIGINFO};sigaction(SIGSYS,&sa,0);
 if(argc!=4)return 2;
 void *lib=dlopen(argv[1],RTLD_NOW|RTLD_LOCAL);
 if(!lib){fprintf(stderr,"%s\n",dlerror());return 3;}
 entry start=(entry)dlsym(lib,"hostfxr_main_startupinfo");
 if(!start)return 4;
 const char *args[]={argv[0],"--no-console"};
 return start(2,args,argv[0],argv[2],argv[3]);
}
