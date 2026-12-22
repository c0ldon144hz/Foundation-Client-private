#include "imgui_app.hpp"
#include "installer.hpp"
#include <shellapi.h>
#include <iostream>

using namespace foundation;
namespace {
void moduleProbe(Connection& connection) {
    auto modules = readModules(connection);
    auto current = *std::find_if(modules.begin(), modules.end(), [](const auto& module) { return module.id == "monitor"; });
    connection.write("SET 1 1 monitor " + std::to_string(current.revision) + " enabled " + (current.enabled ? "0" : "1"));
    auto response = fields(connection.read());
    if (response.size() != 9 || response[0] != "ACK" || response[1] != "1" || response[2] != "1") throw std::runtime_error("Missing setting acknowledgement.");
    auto confirmed = parseModule(response, 3);
    if (confirmed.enabled == current.enabled || confirmed.revision != current.revision + 1) throw std::runtime_error("Setting was not confirmed.");
    connection.write("SET 1 2 monitor " + std::to_string(confirmed.revision) + " value 9000");
    if (connection.read() != "REJECT 1 2 OUT_OF_RANGE") throw std::runtime_error("Agent accepted an invalid setting.");
    auto refreshed = readModules(connection);
    auto latest = *std::find_if(refreshed.begin(), refreshed.end(), [](const auto& module) { return module.id == "monitor"; });
    if (latest.revision != confirmed.revision || latest.value != current.value) throw std::runtime_error("Rejected setting mutated client state.");
    connection.write("SET 1 3 monitor " + std::to_string(latest.revision) + " enabled " + (current.enabled ? "1" : "0"));
    auto restored = fields(connection.read());
    if (restored.size() != 9 || restored[0] != "ACK" || restored[2] != "3" || parseModule(restored, 3).enabled != current.enabled)
        throw std::runtime_error("Could not restore original module state.");
    readStats(connection); readEvents(connection);
}
}
int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show) {
    bool probe = false, attachProbe = false, modulesProbe = false;
    std::wstring pid;
    std::filesystem::path config, java, mods, preferences;
    try {
        int count = 0; auto args = CommandLineToArgvW(GetCommandLineW(), &count);
        if (!args) throw std::runtime_error("Cannot read command-line arguments.");
        bool invalid = false;
        for (int i = 1; i < count; ++i) {
            std::wstring arg = args[i];
            if (arg == L"--probe") probe = true;
            else if (arg == L"--module-probe") { probe = true; modulesProbe = true; }
            else if (arg == L"--attach-probe") { probe = true; attachProbe = true; }
            else if (arg == L"--jdk" && i + 1 < count) java = std::filesystem::path(args[++i]) / L"bin/java.exe";
            else if (arg == L"--pid" && i + 1 < count) pid = args[++i];
            else if (arg == L"--config" && i + 1 < count) config = args[++i];
            else if (arg == L"--mods" && i + 1 < count) mods = std::filesystem::absolute(args[++i]);
            else if (arg == L"--ui-preferences" && i + 1 < count) preferences = args[++i];
            else invalid = true;
        }
        LocalFree(args);
        if (invalid || (!pid.empty() && !attachProbe)) throw std::runtime_error("Usage: injectable-client.exe [--config <path>] [--jdk <JDK directory>] [--mods <folder>] [--ui-preferences <path>] [--probe | --module-probe | --attach-probe --pid <pid>]");
        if (config.empty()) config = defaultConfig(); config = std::filesystem::absolute(config);
        if (java.empty()) java = discoverJava();
        if (mods.empty()) mods = defaultModsFolder();
        if (preferences.empty()) preferences = config.parent_path() / L"ui.properties";
        preferences = std::filesystem::absolute(preferences).lexically_normal();
        if (CompareStringOrdinal(config.lexically_normal().c_str(), -1, preferences.c_str(), -1, TRUE) == CSTR_EQUAL)
            throw std::runtime_error("Interface preferences must use a different file from the shared connection configuration.");
        if (probe) {
            auto settings = loadConfig(config); Target target; std::atomic<bool> cancel{false};
            auto event = [](const std::vector<std::string>&) {};
            if (attachProbe) {
                bool found = false;
                for (const auto& candidate : runHelper(java, {L"list", config.wstring()}, cancel, event))
                    if (widen(candidate.pid) == pid) { target = candidate; found = true; break; }
                if (!found) throw std::runtime_error("Explicit PID is missing, stale, or not a registered local test JVM.");
                runHelper(java, {L"attach", widen(target.pid), widen(target.start), widen(target.instance), config.wstring(),
                    distributionDirectory().wstring()}, cancel, event, &target);
            }
            Winsock winsock; Connection connection; connection.connect(settings.port); connection.authenticate(settings);
            if (attachProbe) connection.verifyIdentity(target.pid, target.instance);
            if (modulesProbe) moduleProbe(connection);
            connection.ping(); connection.goodbye(); return 0;
        }
        ClientController client(config);
        return runInterface(instance, show, client, java, mods, std::filesystem::absolute(preferences));
    } catch (const std::exception& e) {
        if (probe) { std::cerr << "[foundation] " << e.what() << '\n'; OutputDebugStringA(e.what()); }
        else MessageBoxA(nullptr, e.what(), "Foundation Client 1.0 - startup error", MB_OK | MB_ICONERROR);
        return 1;
    }
}
