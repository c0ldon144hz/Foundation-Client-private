#pragma once
#include "helper.hpp"
#include <array>
#include <iterator>
#include <optional>

// Puts the Foundation game mod and this app's agent into a Fabric mods folder.
// Fabric applies a mod's hooks while the game starts, so a new install needs one restart.
namespace foundation {
using Version = std::array<int, 3>;
inline std::optional<Version> gameJarVersion(const std::wstring& name) {
    const std::wstring prefix = L"foundation-game-", suffix = L".jar";
    if (name.size() <= prefix.size() + suffix.size() || name.rfind(prefix, 0) != 0 ||
        name.compare(name.size() - suffix.size(), suffix.size(), suffix) != 0) return std::nullopt;
    Version version{};
    size_t part = 0, digits = 0;
    for (wchar_t c : name.substr(prefix.size(), name.size() - prefix.size() - suffix.size())) {
        if (c == L'.') { if (!digits || ++part > 2) return std::nullopt; digits = 0; }
        else if (c >= L'0' && c <= L'9' && ++digits <= 5) version[part] = version[part] * 10 + (c - L'0');
        else return std::nullopt;
    }
    if (part != 2 || !digits) return std::nullopt;
    return version;
}
inline std::filesystem::path newestGameJar(const std::filesystem::path& directory) {
    std::filesystem::path best; Version newest{-1, 0, 0};
    std::error_code error;
    for (const auto& entry : std::filesystem::directory_iterator(directory, error)) {
        auto version = gameJarVersion(entry.path().filename().wstring());
        if (version && *version > newest) { newest = *version; best = entry.path(); }
    }
    return best;
}
inline std::filesystem::path defaultModsFolder() {
    wchar_t home[32768];
    DWORD size = GetEnvironmentVariableW(L"APPDATA", home, 32768);
    if (!size || size >= 32768) return {};
    return std::filesystem::path(home) / L".minecraft" / L"mods";
}
inline bool sameFile(const std::filesystem::path& first, const std::filesystem::path& second) {
    std::error_code error;
    auto size = std::filesystem::file_size(first, error);
    if (error || size != std::filesystem::file_size(second, error) || error) return false;
    std::ifstream a(first, std::ios::binary), b(second, std::ios::binary);
    if (!a || !b) return false;
    return std::equal(std::istreambuf_iterator<char>(a), std::istreambuf_iterator<char>(), std::istreambuf_iterator<char>(b));
}
/** Every active copy of the game mod, whatever its version. Fabric refuses to start with two. */
inline std::vector<std::filesystem::path> installedGameJars(const std::filesystem::path& mods) {
    std::vector<std::filesystem::path> result;
    std::error_code error;
    for (const auto& entry : std::filesystem::directory_iterator(mods, error)) {
        auto name = entry.path().filename().wstring();
        if (name.rfind(L"foundation-game-", 0) == 0 && entry.path().extension() == L".jar") result.push_back(entry.path());
    }
    return result;
}
struct InstallState {
    bool ready = false, possible = false, installed = false;
    std::string version, message;
};
inline std::string narrow(const std::wstring& value) {
    std::string text;
    for (wchar_t c : value) text += c < 128 ? static_cast<char>(c) : '?';
    return text;
}
inline InstallState inspectInstall(const std::filesystem::path& source, const std::filesystem::path& mods) {
    InstallState state;
    auto game = newestGameJar(source);
    std::error_code error;
    if (game.empty() || !std::filesystem::exists(source / L"foundation-agent.jar", error)) {
        state.message = "Keep foundation-game and foundation-agent JARs next to this app."; return state;
    }
    auto name = game.stem().wstring();
    state.version = narrow(name.substr(name.rfind(L'-') + 1));
    state.installed = !installedGameJars(mods).empty();
    if (mods.empty() || !std::filesystem::is_directory(mods, error)) {
        state.message = "Mods folder not found. Start the Fabric 1.21.11 profile once, or enter its mods folder."; return state;
    }
    bool api = false;
    for (const auto& entry : std::filesystem::directory_iterator(mods, error)) {
        auto file = entry.path().filename().wstring();
        if (file.rfind(L"fabric-api-", 0) == 0 && entry.path().extension() == L".jar") api = true;
    }
    if (!api) { state.message = "Fabric API is missing from this mods folder. Add it first; Foundation needs it."; return state; }
    state.possible = true;
    auto installed = installedGameJars(mods);
    state.ready = installed.size() == 1 && sameFile(installed[0], game) &&
        sameFile(mods / L"foundation-agent.jar", source / L"foundation-agent.jar");
    state.message = state.ready ? "Foundation " + state.version + " is installed." :
        installed.empty() ? "Foundation is not installed in this Minecraft yet." : "An update to Foundation " + state.version + " is ready to install.";
    return state;
}
/** Older copies are kept beside the new one as .jar.disabled. Nothing changes if any step fails. */
inline void installFoundation(const std::filesystem::path& source, const std::filesystem::path& mods) {
    auto state = inspectInstall(source, mods);
    if (!state.possible) throw std::runtime_error(state.message);
    if (state.ready) return;
    const auto game = newestGameJar(source);
    const auto agent = source / L"foundation-agent.jar";
    const auto gamePart = mods / L"foundation-game.part", agentPart = mods / L"foundation-agent.part";
    std::vector<std::pair<std::filesystem::path, std::filesystem::path>> moved;
    auto move = [](const std::filesystem::path& from, const std::filesystem::path& to) {
        if (!MoveFileExW(from.c_str(), to.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
            throw std::runtime_error("Minecraft is using these files. Close Minecraft, then click Install again.");
    };
    try {
        std::filesystem::copy_file(game, gamePart, std::filesystem::copy_options::overwrite_existing);
        std::filesystem::copy_file(agent, agentPart, std::filesystem::copy_options::overwrite_existing);
        auto old = installedGameJars(mods);
        std::error_code error;
        if (std::filesystem::exists(mods / L"foundation-agent.jar", error)) old.push_back(mods / L"foundation-agent.jar");
        for (const auto& file : old) {
            auto disabled = file; disabled += L".disabled";
            move(file, disabled); moved.emplace_back(disabled, file);
        }
        move(agentPart, mods / L"foundation-agent.jar");
        move(gamePart, mods / game.filename());
    } catch (const std::exception& e) {
        for (const auto& [disabled, original] : moved) MoveFileExW(disabled.c_str(), original.c_str(), MOVEFILE_REPLACE_EXISTING);
        DeleteFileW(gamePart.c_str()); DeleteFileW(agentPart.c_str());
        throw std::runtime_error(dynamic_cast<const std::filesystem::filesystem_error*>(&e) ?
            "Could not write to the mods folder. Check that you can edit it, then try again." : e.what());
    }
}
}