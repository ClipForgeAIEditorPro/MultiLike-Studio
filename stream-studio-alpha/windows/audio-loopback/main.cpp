#define NOMINMAX
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <wrl/client.h>
#include <cstdio>
#include <vector>
#include <io.h>
#include <fcntl.h>
using Microsoft::WRL::ComPtr;
static int fail(const char* stage,HRESULT hr){
 std::fprintf(stderr,"%s: 0x%08lx\n",stage,static_cast<unsigned long>(hr));return 1;
}
static int capture(){
 ComPtr<IMMDeviceEnumerator> enumerator;
 HRESULT hr=CoCreateInstance(__uuidof(MMDeviceEnumerator),nullptr,CLSCTX_ALL,IID_PPV_ARGS(&enumerator));
 if(FAILED(hr))return fail("enumerator",hr);
 ComPtr<IMMDevice> endpoint;
 hr=enumerator->GetDefaultAudioEndpoint(eRender,eMultimedia,&endpoint);
 if(FAILED(hr))return fail("endpoint",hr);
 ComPtr<IAudioClient> client;
 hr=endpoint->Activate(__uuidof(IAudioClient),CLSCTX_ALL,nullptr,reinterpret_cast<void**>(client.GetAddressOf()));
 if(FAILED(hr))return fail("activate",hr);
 WAVEFORMATEX format{};
 format.wFormatTag=WAVE_FORMAT_PCM;format.nChannels=2;format.nSamplesPerSec=48000;
 format.wBitsPerSample=16;format.nBlockAlign=4;format.nAvgBytesPerSec=192000;
 hr=client->Initialize(AUDCLNT_SHAREMODE_SHARED,AUDCLNT_STREAMFLAGS_LOOPBACK|AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM|AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,1000000,0,&format,nullptr);
 if(FAILED(hr))return fail("initialize",hr);
 ComPtr<IAudioCaptureClient> reader;
 hr=client->GetService(IID_PPV_ARGS(&reader));
 if(FAILED(hr))return fail("service",hr);
 _setmode(_fileno(stdout),_O_BINARY);
 setvbuf(stdout,nullptr,_IONBF,0);
 hr=client->Start();
 if(FAILED(hr))return fail("start",hr);
 int result=0;
 for(;;){
  UINT32 pending=0;
  hr=reader->GetNextPacketSize(&pending);
  if(FAILED(hr)){result=fail("packet",hr);break;}
  if(!pending){Sleep(5);continue;}
  BYTE* data=nullptr;UINT32 frames=0;DWORD flags=0;
  hr=reader->GetBuffer(&data,&frames,&flags,nullptr,nullptr);
  if(FAILED(hr)){result=fail("buffer",hr);break;}
  const size_t bytes=static_cast<size_t>(frames)*format.nBlockAlign;
  std::vector<BYTE> silence;
  if(flags&AUDCLNT_BUFFERFLAGS_SILENT){silence.resize(bytes,0);data=silence.data();}
  bool ok=bytes==0||std::fwrite(data,1,bytes,stdout)==bytes;
  hr=reader->ReleaseBuffer(frames);
  if(FAILED(hr)){result=fail("release",hr);break;}
  if(!ok)break;
 }
 client->Stop();return result;
}
int main(){
 HRESULT hr=CoInitializeEx(nullptr,COINIT_MULTITHREADED);
 if(FAILED(hr))return fail("COM",hr);
 int result=capture();CoUninitialize();return result;
}
