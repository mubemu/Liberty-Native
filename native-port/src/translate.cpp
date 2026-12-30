// Liberty Native setup tool. The working directory and manifest are app-private.
#include <chrono>
#include <cstdio>
#include <filesystem>
#include <string_view>
#include <rex/codegen/project_recompiler.h>
#include <rex/diagnostics/policy.h>
#include <rex/logging.h>
namespace fs=std::filesystem;
alignas(64) thread_local volatile char tls_pad;
struct Progress final : rex::codegen::ProgressReporter {
    void phaseChanged(std::string_view value) override {
        std::printf("phase %.*s\n", int(value.size()), value.data());
        std::fflush(stdout);
    }
    void moduleStarted(std::string_view, std::size_t, std::size_t) override {phaseChanged("Loading");}
    void moduleFinished(std::chrono::milliseconds) override {phaseChanged("Translated");}
    void projectPhaseStarted(std::string_view value) override {phaseChanged(value);}
    void projectPhaseFinished() override {}
};
int main(int argc,char** argv) {
    tls_pad = 0;
    if(argc==2 && std::string_view(argv[1])=="--version") {
        std::puts("Liberty Native translator 1.1.0 arm64-v8a");
        return 0;
    }
    if(argc!=1) return 2;
    try {
        rex::diagnostics::Configure(true,"logging");
        auto config=rex::BuildLogConfig(nullptr,"error",{});
        config.log_to_console=true;
        rex::InitLogging(config);
        auto m=rex::codegen::ManifestConfig::Load(fs::current_path()/"gta4_manifest.toml");
        if(!m || m->projectName!="gta4" || !m->modules.empty() ||
           m->entrypoint.recompiler.filePath!="input/default.xex" ||
           m->entrypoint.recompiler.outDirectoryPath!="generated") return 3;
        Progress progress;
        rex::codegen::ProjectRecompiler translator(std::move(*m));
        const auto result=translator.Run({.reporter=&progress});
        if(!result) {
            std::fprintf(stderr,"Translation failed: %s\n", result.error().message.c_str());
            return 4;
        }
        return 0;
    } catch (const std::exception& e) {
        std::fprintf(stderr,"Translation failed: %s\n", e.what());
        return 5;
    }
}
