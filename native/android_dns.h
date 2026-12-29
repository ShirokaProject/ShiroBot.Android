#include <sys/un.h>
#include <sys/time.h>
#include <stddef.h>
static int android_lookup(struct address *buf,const char *name,int family){
 const char *path=getenv("SHIROBOT_DNS");
 if(!path || strlen(path)>=sizeof(((struct sockaddr_un*)0)->sun_path))return EAI_AGAIN;
 struct sockaddr_un addr={.sun_family=AF_UNIX};
 strcpy(addr.sun_path+1,path);
 int fd=socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);
 if(fd<0)return EAI_AGAIN;
 struct timeval t={.tv_sec=8};
 setsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&t,sizeof t);
 setsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&t,sizeof t);
 int n=0,rc=EAI_AGAIN;
 size_t len=strlen(name);
 if(connect(fd,(void*)&addr,offsetof(struct sockaddr_un,sun_path)+1+strlen(path))||!len||len>255)goto done;
 unsigned char msg[256];msg[0]=len;memcpy(msg+1,name,len);
 if(send(fd,msg,len+1,MSG_NOSIGNAL)!=len+1)goto done;
 while(n<MAXADDRS){
  unsigned char size,ip[16];
  if(recv(fd,&size,1,0)!=1)goto done;
  if(!size){rc=EAI_NONAME;break;}
  if(size!=4&&size!=16)goto done;
  if(recv(fd,ip,size,MSG_WAITALL)!=size)goto done;
  int af=size==4?AF_INET:AF_INET6;
  if(family!=AF_UNSPEC&&family!=af)continue;
  buf[n]=(struct address){.family=af};
  memcpy(buf[n++].addr,ip,size);
 }
done:
 close(fd);return n?n:rc;
}
