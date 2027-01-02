// Translate the caller's retail shader containers when the title registers them.
// DXC runs on workers. Only the native render worker waits for an actual module.
#include "disc_shaders.h"
#include "xenos/shader_recompiler.h"
#include "xenos/shader_common.h"
#include "shader_overrides/shader_override_cache.h"
#include "common_text.h"
#include <rex/graphics/gta4_native/disc_shader_abi.h>
#include <android/log.h>
#include <dxcapi.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <filesystem>
#include <fstream>
#include <future>
#include <memory>
#include <mutex>
#include <thread>
#include <unistd.h>

// This build uses stock shaders from the game for both game and video draws.
const ShaderOverrideCacheEntry g_shaderOverrideEntries[1]{};
const size_t g_shaderOverrideEntryCount=0;

namespace ln {
namespace {
std::atomic<uint32_t> queued{}, finished{};
}

extern "C" __attribute__((visibility("default"))) uint64_t liberty_shader_progress_v1() {
  // No compiler is created while the launcher polls for first-run progress.
  auto done = finished.load(std::memory_order_acquire);
  return (uint64_t(queued.load(std::memory_order_acquire)) << 32) | done;
}

namespace {
namespace fs=std::filesystem;
using Words=std::vector<uint32_t>;
using Bytes=std::vector<uint8_t>;
using Input=std::shared_ptr<const Bytes>;
struct Program { Words early,late; };
constexpr uint32_t kMagic=0x07230203;
constexpr size_t kMaxWords=512u*1024;
constexpr uint32_t kAlpha=SPEC_CONSTANT_ALPHA_TEST_CAPABILITY_MASK;
constexpr char kLog[]="LibertyShaders";

bool HasLate(const ShaderCacheEntry& e) {
  return (e.specConstantsMask & kAlpha) == kAlpha;
}
bool IsFragment(const ShaderCacheEntry& e) {
  return std::strstr(e.filename,"_ps")!=nullptr;
}
bool ValidModule(const Words& w,bool pixel) {
  if(w.size()<10 || w.size()>kMaxWords || w[0]!=kMagic || w[3]==0) return false;
  bool entry=false;
  for(size_t i=5;i<w.size();){
    const size_t len=w[i]>>16;
    if(!len || len>w.size()-i) return false;
    if((w[i]&65535)==15){
      if(len<4 || w[i+1]!=(pixel?4u:0u))return false;
      entry=true;
    }
    i+=len;
  }
  return entry;
}
thread_local CComPtr<IDxcCompiler3> dxc;
bool Compile(std::string_view code, bool pixel, Words& result) {
  // Loading DXC only for cache misses saves cold-start work on subsequent launches.
  static auto create=[]() -> DxcCreateInstanceProc {
    void* module=dlopen("libdxcompiler.so", RTLD_NOW | RTLD_LOCAL);
    if(!module) {
      __android_log_print(ANDROID_LOG_ERROR,kLog,"Cannot load compiler: %s",dlerror());
      return nullptr;
    }
    return reinterpret_cast<DxcCreateInstanceProc>(dlsym(module,"DxcCreateInstance"));
  }();
  if(!create) return false;
  if(!dxc && FAILED(create(CLSID_DxcCompiler,IID_PPV_ARGS(&dxc))))return false;
  const wchar_t* args[]={L"-E",L"shaderMain",L"-T",pixel?L"ps_6_0":L"vs_6_0",
      L"-HV",L"2021",L"-all-resources-bound",L"-DGTA4_RECOMP",L"-spirv",
      L"-fvk-use-dx-layout",L"-Qstrip_debug",
      pixel?L"-DXENOS_RECOMP_PIXEL_SHADER":L"-fvk-invert-y"};
  DxcBuffer source{code.data(),code.size(),DXC_CP_UTF8};
  CComPtr<IDxcResult> compiled;
  if(FAILED(dxc->Compile(&source,args,std::size(args),nullptr,IID_PPV_ARGS(&compiled))) || !compiled)
    return false;
  HRESULT status=E_FAIL;
  if(FAILED(compiled->GetStatus(&status))||FAILED(status)){
    CComPtr<IDxcBlobUtf8> messages;
    compiled->GetOutput(DXC_OUT_ERRORS,IID_PPV_ARGS(&messages),nullptr);
    __android_log_print(ANDROID_LOG_ERROR,kLog,"DXC %08x %.480s",unsigned(status),
                        messages?messages->GetStringPointer():"");
    return false;
  }
  CComPtr<IDxcBlob> object;
  if(FAILED(compiled->GetResult(&object))||!object)return false;
  size_t bytes=object->GetBufferSize();
  if(!bytes||bytes%4||bytes>4*kMaxWords)return false;
  result.resize(bytes/4);
  std::memcpy(result.data(),object->GetBufferPointer(),bytes);
  return ValidModule(result,pixel);
}
bool Translate(const ShaderCacheEntry& e,const Bytes& source, Program& result) {
  const bool pixel=IsFragment(e);
  auto emit=[&](Words& output,bool early) {
    ShaderRecompiler shader{};
    shader.recompile(source.data(),kCommonText,early);
    if(shader.isPixelShader!=pixel || shader.usedTextureMask!=e.usedTextureMask ||
       shader.specConstantsMask!=e.specConstantsMask) {
      __android_log_print(ANDROID_LOG_ERROR,kLog,
          "Interface mismatch %016llx stage=%u texture=%x/%x spec=%x/%x",
          (unsigned long long)e.hash,unsigned(shader.isPixelShader),shader.usedTextureMask,
          e.usedTextureMask,shader.specConstantsMask,e.specConstantsMask);
      return false;
    }
    return Compile(shader.out,pixel,output);
  };
  return emit(result.early,true)&&(!HasLate(e)||emit(result.late,false));
}

// The cache lives under Context.getCacheDir(), never on the card alongside game data.
struct Header {
  uint64_t revision,hash,checksum;
  uint32_t early,late;
};
static_assert(sizeof(Header)==32);
constexpr uint64_t kRevision=kDiscProgramRevision;
uint64_t Checksum(const Program& p){
  return XXH3_64bits_withSeed(p.late.data(),p.late.size()*4,
                              XXH3_64bits(p.early.data(),p.early.size()*4));
}
bool Read(const fs::path& path,const ShaderCacheEntry& e,Program& result) {
  if(path.empty())return false;
  std::ifstream in(path,std::ios::binary);
  Header h{};
  if(!in.read(reinterpret_cast<char*>(&h),sizeof(h))||h.revision!=kRevision||
     h.hash!=e.hash||h.early<10||h.early>kMaxWords||h.late>kMaxWords||
     bool(h.late)!=HasLate(e))return false;
  Program p;
  auto read=[&](Words& w,uint32_t count){
    w.resize(count);
    return in.read(reinterpret_cast<char*>(w.data()),count*4)&&ValidModule(w,IsFragment(e));
  };
  if(!read(p.early,h.early)||(h.late&&!read(p.late,h.late))||
     in.peek()!=std::char_traits<char>::eof()||h.checksum!=Checksum(p))return false;
  result=std::move(p);
  return true;
}
void Write(const fs::path& path,const ShaderCacheEntry& e,const Program& p){
  if(path.empty())return;
  const auto tmp=path.string()+".new";
  std::ofstream out(tmp,std::ios::binary|std::ios::trunc);
  Header h{kRevision,e.hash,Checksum(p),uint32_t(p.early.size()),uint32_t(p.late.size())};
  out.write(reinterpret_cast<const char*>(&h),sizeof(h));
  for(auto& w:{&p.early,&p.late})if(!w->empty())
    out.write(reinterpret_cast<const char*>(w->data()),w->size()*4);
  out.close();
  if(!out||std::rename(tmp.c_str(),path.c_str()))std::remove(tmp.c_str());
}
struct Job {
  const ShaderCacheEntry* entry{};
  Input data;
  std::promise<Program> promise;
};
// The renderer consumes each compiled program once. Keep the compact original
// input in case a Vulkan device reset requires recreating the shader modules.
struct Registration {
  Input input;
  std::future<Program> result;
};
struct Pool {
  fs::path root;
  std::mutex lock;
  std::condition_variable wake;
  std::deque<Job> pending;
  std::unordered_map<uint64_t,Registration> ready;
  std::vector<std::thread> workers;
  std::atomic<unsigned> built{},hits{},failures{};
  bool done=false;
  Pool(){
    if(const char* dir=std::getenv("LN_PIPELINE_DIR");dir&&dir[0]=='/'){
      std::error_code err;
      root=fs::path(dir)/"programs-1";
      fs::create_directories(root,err);
      if(err)root.clear();
    }
    const unsigned cores=std::thread::hardware_concurrency();
    const char* parallel=std::getenv("OD_PARALLEL");
    const unsigned n=parallel && parallel[0]=='1'
        ? std::clamp(cores*3/4,1u,6u) : std::clamp(cores/2,1u,3u);
    workers.reserve(n);
    for(unsigned i=0;i<n;i++) {
      try { workers.emplace_back([this]{Run();}); }
      catch(const std::system_error&){if(workers.empty())throw;break;}
    }
    __android_log_print(ANDROID_LOG_INFO,kLog,"Native Vulkan ready, %zu compiler workers",workers.size());
  }
  ~Pool() {
    {std::lock_guard guard(lock); done=true;}
    wake.notify_all();
    for(auto& t:workers)t.join();
  }
  void Run(){
    pthread_setname_np(pthread_self(),"LN-Shader");
    while(true){
      Job job;
      {
        std::unique_lock guard(lock);
        auto available=[this]{return done||!pending.empty();};
        if(dxc && !wake.wait_for(guard,std::chrono::seconds(3),available)) {
          guard.unlock();
          dxc.Release();
          continue;
        }
        if(!dxc)wake.wait(guard,available);
        if(done)return;
        job=std::move(pending.front());
        pending.pop_front();
      }
      Program p;
      const auto& e=*job.entry;
      bool ok=false;
      try {
        fs::path path=root.empty()?fs::path{}:root/fmt::format("{:016x}.spvbin",e.hash);
        if(Read(path,e,p)){++hits;ok=true;}
        else if(Translate(e,*job.data,p)){
          ok=true;
          ++built;
          Write(path,e,p);
        }
      } catch(const std::exception& ex) {
        __android_log_print(ANDROID_LOG_ERROR,kLog,"Exception %.150s",ex.what());
      } catch(...) {}
      if(!ok){
        p={};++failures;
        __android_log_print(ANDROID_LOG_ERROR,kLog,"Program unavailable %016llx",
                            (unsigned long long)e.hash);
      }
      job.promise.set_value(std::move(p));
      auto completed=++finished;
      if(completed==1||completed%100==0)
        __android_log_print(ANDROID_LOG_INFO,kLog,"built=%u cached=%u failed=%u",
                            built.load(),hits.load(),failures.load());
    }
  }
};
Pool& Compiler(){static Pool pool;return pool;}
}

bool QueueShader(const void* src,size_t size){
  if(!src||size<sizeof(ShaderContainer)||
     size>rex::graphics::gta4_native::kMaxDiscShaderBytes)return false;
  auto hash=XXH3_64bits(src,size);
  auto it=std::lower_bound(std::begin(g_shaderCacheEntries),std::end(g_shaderCacheEntries),hash,
                           [](const auto& e,uint64_t id){return e.hash<id;});
  if(it==std::end(g_shaderCacheEntries)||it->hash!=hash){
    __android_log_print(ANDROID_LOG_WARN,kLog,"Unsupported program %016llx (%zu)",
                        (unsigned long long)hash,size);
    return false;
  }
  auto& pool=Compiler();
  std::lock_guard guard(pool.lock);
  if(pool.ready.contains(hash))return true;
  // The original guest registration may relocate the container immediately on return.
  Job job;
  job.entry=it;
  auto bytes=std::make_shared<Bytes>(size);
  std::memcpy(bytes->data(),src,size);
  if(XXH3_64bits(bytes->data(),size)!=hash)return false;
  const auto* c=reinterpret_cast<const ShaderContainer*>(bytes->data());
  const uint32_t v=c->virtualSize,phy=c->physicalSize,table=c->constantTableOffset,shader=c->shaderOffset;
  if((c->flags&0xffffff00u)!=0x102a1100u || uint64_t(v)+phy!=size ||
     !table || !shader || table+sizeof(ConstantTableContainer)>v ||
     shader+sizeof(Shader)>v || ((c->flags&1u)==0)!=IsFragment(*it))return false;
  const auto* code=reinterpret_cast<const Shader*>(bytes->data()+shader);
  if(uint64_t(code->physicalOffset)+code->size>phy)return false;
  job.data=std::move(bytes);
  pool.ready.emplace(hash,Registration{job.data,job.promise.get_future()});
  pool.pending.emplace_back(std::move(job));
  ++queued;
  pool.wake.notify_one();
  return true;
}
bool GetShader(const ShaderCacheEntry& e,Words& early,Words& late){
  auto& pool=Compiler();
  std::future<Program> task;
  Input input;
  {
    std::lock_guard guard(pool.lock);
    auto it=pool.ready.find(e.hash);
    if(it==pool.ready.end()){
      __android_log_print(ANDROID_LOG_ERROR,kLog,"Missing input %016llx",
                          (unsigned long long)e.hash);
      return false;
    }
    task=std::move(it->second.result);
    if(!task.valid())input=it->second.input;
  }
  Program p;
  if(task.valid()) {
    p=task.get();
  } else {
    // Duplicate registrations usually resolve in resources_by_hash_.
    // A newly created device may have neither those resources nor a disk cache.
    const auto path=pool.root.empty()?fs::path{}:pool.root/fmt::format("{:016x}.spvbin",e.hash);
    if(!Read(path,e,p)&&(!input||!Translate(e,*input,p)))return false;
  }
  early=std::move(p.early);
  late=std::move(p.late);
  return !early.empty();
}
}
