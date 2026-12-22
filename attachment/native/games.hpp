#pragma once
#include "installer.hpp"
#include <tlhelp32.h>
#include <shellapi.h>
#include <algorithm>
#include <condition_variable>
#include <cstdint>
#include <cwctype>
#include <map>
#include <mutex>

// Finds Minecraft games that this Windows account is running on this PC. It only looks: command lines are read for the
// game folder, version and loader and then dropped (they can hold a sign-in token), and nothing is attached to.
namespace foundation {
struct Game {
    DWORD pid = 0;
    std::uint64_t start = 0;
    double age = 0;
    bool minecraft = false, fabric = false, lunar = false;
    std::string version, launcher = "Local game", place;
    std::filesystem::path folder;
    std::optional<Target> target;
};
enum class Phase { Unsupported, Starting, Ready };
/** The theme picked in the in-game menu (Foundation 2.9 and later), written 0xAARRGGBB, so the app can match it. */
struct GamePalette {
    bool set = false;
    std::uint32_t accent = 0xffa78bfa, accent2 = 0xff7c5cfc, background = 0xff0c0c10, panel = 0xff131318, elevated = 0xff1a1a22,
        enabled = 0xff8b5cf6, text = 0xfff5f5f7, subtext = 0xff93939f, border = 0x14ffffff, error = 0xffff607d;
    int radius = 9;
};
struct GameView { Game game; InstallState install; Phase phase = Phase::Unsupported; std::string reason; int accent = 0; GamePalette palette; };
struct Search { std::vector<GameView> games; InstallState fallback; int accent = 0; GamePalette palette; unsigned count = 0; };

inline std::wstring lowered(std::wstring text) { for (auto& c : text) c = static_cast<wchar_t>(std::towlower(c)); return text; }
inline bool has(const std::wstring& text, const wchar_t* part) { return text.find(part) != std::wstring::npos; }
/** "fabric-loader-0.19.3-1.21.11" and "1.21.11-0.18.4" both mean 1.21.11. */
inline std::string gameVersion(const std::wstring& id) {
    auto cut = id.rfind(L"fabric-loader-", 0) == 0 ? id.substr(id.rfind(L'-') + 1) : id.substr(0, id.find(L'-'));
    return !cut.empty() && cut[0] >= L'0' && cut[0] <= L'9' && cut.size() <= 16 ? narrow(cut) : std::string();
}
inline void readCommandLine(Game& game, const std::vector<std::wstring>& args) {
    std::wstring brand;
    for (size_t i = 0; i < args.size(); ++i) {
        const auto& arg = args[i]; const bool more = i + 1 < args.size();
        if (arg == L"--gameDir" && more) { std::filesystem::path folder = args[++i]; if (folder.is_absolute()) game.folder = folder.lexically_normal(); }
        else if (arg == L"--version" && more) game.version = gameVersion(args[++i]);
        else if (arg == L"--accessToken" && more) ++i;
        else if (arg.rfind(L"-Dminecraft.launcher.brand=", 0) == 0) brand = lowered(arg.substr(27));
        else if (has(arg, L"net.fabricmc.loader.impl.launch.knot.KnotClient")) game.fabric = game.minecraft = true;
        else if (has(arg, L"net.minecraft.client.main.Main") || has(arg, L"com.modrinth.theseus")) game.minecraft = true;
        else if (has(arg, L"com.moonsworth.lunar")) game.lunar = game.minecraft = true;
    }
    const auto folder = lowered(game.folder.wstring());
    if (game.lunar || has(folder, L"\\.lunarclient")) { game.lunar = true; game.launcher = "Lunar Client"; }
    else if (has(brand, L"theseus") || has(brand, L"modrinth") || has(folder, L"\\modrinthapp\\")) game.launcher = "Modrinth";
    else if (has(brand, L"prism") || has(folder, L"\\prismlauncher\\")) game.launcher = "Prism Launcher";
    else if (has(folder, L"\\curseforge\\")) game.launcher = "CurseForge";
    else if (brand == L"minecraft-launcher") game.launcher = "Minecraft Launcher";
}
/** "Minecraft* 1.21.11 - Singleplayer" */
inline void readTitle(Game& game, const std::wstring& title) {
    if (title.rfind(L"Lunar Client", 0) == 0) { game.minecraft = game.lunar = true; game.launcher = "Lunar Client"; return; }
    if (title.rfind(L"Minecraft", 0) != 0) return;
    auto dash = title.find(L" - ");
    auto name = title.substr(0, dash); auto space = name.find(L' ');
    auto version = space == std::wstring::npos ? std::string() : gameVersion(name.substr(space + 1));
    if (version.empty()) return;
    game.minecraft = true; game.version = version;
    auto place = dash == std::wstring::npos ? std::wstring() : title.substr(dash + 3);
    game.place = place.empty() ? "Main menu" : place.rfind(L"Multiplayer", 0) == 0 ? "Multiplayer" : narrow(place.substr(0, 24));
}
inline void decide(GameView& view) {
    const auto& game = view.game;
    auto set = [&](Phase phase, std::string reason) { view.phase = phase; view.reason = std::move(reason); };
    if (game.lunar) return set(Phase::Unsupported, "Lunar Client can't load Foundation. Use a Fabric 1.21.11 profile.");
    if (game.version.empty()) return game.age < 75 ? set(Phase::Starting, "Minecraft is still starting.") :
        set(Phase::Unsupported, "Couldn't tell which version this is.");
    if (game.version != "1.21.11") return set(Phase::Unsupported, "Foundation needs Minecraft 1.21.11. This is " + game.version + ".");
    if (!game.fabric && !game.target) return set(Phase::Unsupported, "This game runs without Fabric. Start a Fabric 1.21.11 profile.");
    if (game.target) return set(Phase::Ready, "Ready to inject.");
    if (!game.folder.empty() && !view.install.possible) return set(Phase::Unsupported, view.install.message);
    // With Foundation installed the game announces itself when it is done loading, so give it the time to.
    if (game.age < 75 && (view.install.installed || game.place.empty())) return set(Phase::Starting, "Minecraft is still starting.");
    set(Phase::Ready, "Ready to inject. No restart needed.");
}
/** How to reach it: through the agent it started with, or, with no instance named, by loading everything now. */
inline Target reach(const GameView& view) {
    if (view.game.target && view.install.installed) return *view.game.target;
    return {std::to_string(view.game.pid), std::to_string(view.game.start), "", "FABRIC", "1.21.11"};
}
inline std::string settingsText(const std::filesystem::path& gameFolder) {
    std::ifstream in(gameFolder / L"config" / L"foundation-game" / L"settings.json", std::ios::binary);
    std::string text(262144, '\0'); in.read(text.data(), static_cast<std::streamsize>(text.size()));
    text.resize(static_cast<size_t>(in.gcount() > 0 ? in.gcount() : 0));
    return text;
}
/** The "palette" object of the game's settings. Values it lacks, or can't be read, keep Midnight's. */
inline GamePalette gamePalette(const std::filesystem::path& gameFolder) {
    GamePalette palette; auto text = settingsText(gameFolder);
    auto start = text.find("\"palette\"");
    if (start == std::string::npos) return palette;
    auto open = text.find('{', start), close = open == std::string::npos ? open : text.find('}', open);
    if (close == std::string::npos) return palette;
    auto block = text.substr(open, close - open);
    auto number = [&](const char* key, long long& out) {
        auto at = block.find(std::string("\"") + key + "\"");
        if (at == std::string::npos) return false;
        auto colon = block.find(':', at);
        if (colon == std::string::npos) return false;
        char* end = nullptr; const char* from = block.c_str() + colon + 1;
        long long value = std::strtoll(from, &end, 10);
        if (end == from) return false;
        out = value; return true;
    };
    struct Field { const char* key; std::uint32_t* into; };
    Field fields[]{{"accent", &palette.accent}, {"accent2", &palette.accent2}, {"background", &palette.background}, {"panel", &palette.panel},
        {"elevated", &palette.elevated}, {"enabled", &palette.enabled}, {"text", &palette.text}, {"subtext", &palette.subtext},
        {"border", &palette.border}, {"error", &palette.error}};
    int found = 0; long long value = 0;
    for (auto& field : fields) if (number(field.key, value)) { *field.into = static_cast<std::uint32_t>(value); ++found; }
    if (number("radius", value) && value >= 0 && value <= 14) palette.radius = static_cast<int>(value);
    // Text and surfaces always stay visible, whatever the file says.
    for (auto* opaque : {&palette.accent, &palette.accent2, &palette.background, &palette.panel, &palette.elevated, &palette.enabled, &palette.text, &palette.subtext, &palette.error})
        *opaque |= 0xff000000u;
    palette.set = found > 0;
    return palette;
}
/** The accent picked in the in-game menu, as its place in Violet, Pink, Blue, Mint, Amber, Rose. */
inline int menuAccent(const std::filesystem::path& gameFolder) {
    auto text = settingsText(gameFolder);
    auto key = text.find("\"menuAccent\"");
    if (key == std::string::npos) return 0;
    auto open = text.find('"', key + 12), close = open == std::string::npos ? open : text.find('"', open + 1);
    if (close == std::string::npos) return 0;
    auto name = text.substr(open + 1, close - open - 1);
    const char* names[]{"VIOLET", "PINK", "BLUE", "MINT", "AMBER", "ROSE"};
    for (int i = 0; i < 6; ++i) if (name == names[i]) return i;
    return 0;
}
/** The note a game's own Foundation agent leaves once it can be injected into. */
inline std::optional<Target> readTarget(const std::filesystem::path& config, DWORD pid, std::uint64_t start) {
    auto file = config.parent_path() / L"instances" / (std::to_wstring(pid) + L".properties");
    std::error_code error; auto size = std::filesystem::file_size(file, error);
    if (error || size > 1024) return std::nullopt;
    std::ifstream in(file); std::map<std::string, std::string> values;
    for (std::string line; std::getline(in, line);) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        auto equal = line.find('='); if (equal != std::string::npos) values[line.substr(0, equal)] = line.substr(equal + 1);
    }
    const auto& id = values["instance"];
    if (values["pid"] != std::to_string(pid) || values["start"] != std::to_string(start) || values["mode"] != "FABRIC" ||
        id.size() != 36 || id.find_first_not_of("0123456789abcdef-") != std::string::npos) return std::nullopt;
    return Target{values["pid"], values["start"], id, values["mode"], values["version"]};
}
namespace detail {
inline std::vector<char> owner(HANDLE process) {
    HANDLE raw = nullptr;
    if (!OpenProcessToken(process, TOKEN_QUERY, &raw)) return {};
    Handle token(raw); DWORD size = 0; GetTokenInformation(raw, TokenUser, nullptr, 0, &size);
    std::vector<char> user(size);
    if (!size || !GetTokenInformation(raw, TokenUser, user.data(), size, &size)) return {};
    auto sid = reinterpret_cast<TOKEN_USER*>(user.data())->User.Sid;
    auto bytes = reinterpret_cast<char*>(sid);
    return {bytes, bytes + GetLengthSid(sid)};
}
inline std::vector<std::wstring> arguments(HANDLE process) {
    struct Text { USHORT length, maximum; PWSTR buffer; };
    using Query = LONG(WINAPI*)(HANDLE, int, PVOID, ULONG, PULONG);
    static const auto query = reinterpret_cast<Query>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtQueryInformationProcess")));
    constexpr int commandLine = 60;
    ULONG size = 0;
    if (!query) return {};
    query(process, commandLine, nullptr, 0, &size);
    if (size < sizeof(Text) || size > 1 << 20) return {};
    std::vector<char> data(size + 2);
    if (query(process, commandLine, data.data(), size, &size) < 0) return {};
    auto text = reinterpret_cast<Text*>(data.data());
    std::wstring line(text->buffer, text->length / sizeof(wchar_t));
    int count = 0; auto parsed = line.empty() ? nullptr : CommandLineToArgvW(line.c_str(), &count);
    std::vector<std::wstring> result;
    if (parsed) { result.assign(parsed, parsed + count); LocalFree(parsed); }
    SecureZeroMemory(line.data(), line.size() * sizeof(wchar_t)); SecureZeroMemory(data.data(), data.size());
    return result;
}
inline std::map<DWORD, std::wstring> titles() {
    std::map<DWORD, std::wstring> result;
    EnumWindows([](HWND window, LPARAM data) -> BOOL {
        wchar_t title[160]; DWORD pid = 0;
        if (IsWindowVisible(window) && GetWindowTextW(window, title, 160) > 0 && GetWindowThreadProcessId(window, &pid))
            reinterpret_cast<std::map<DWORD, std::wstring>*>(data)->emplace(pid, title);
        return TRUE;
    }, reinterpret_cast<LPARAM>(&result));
    return result;
}
}
inline std::vector<Game> findGames(const std::filesystem::path& config) {
    std::vector<Game> games;
    Handle list(CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0));
    if (list.get() == INVALID_HANDLE_VALUE) return games;
    const auto self = detail::owner(GetCurrentProcess()); const auto titles = detail::titles();
    FILETIME clock{}; GetSystemTimeAsFileTime(&clock);
    auto millis = [](FILETIME time) { return ((static_cast<std::uint64_t>(time.dwHighDateTime) << 32) | time.dwLowDateTime) / 10000 - 11644473600000ULL; };
    PROCESSENTRY32W entry{}; entry.dwSize = sizeof(entry);
    for (BOOL next = Process32FirstW(list.get(), &entry); next; next = Process32NextW(list.get(), &entry)) {
        if (_wcsicmp(entry.szExeFile, L"javaw.exe") && _wcsicmp(entry.szExeFile, L"java.exe")) continue;
        Handle process(OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, entry.th32ProcessID));
        FILETIME created{}, ended{}, kernel{}, user{};
        if (!process.get() || self.empty() || detail::owner(process.get()) != self ||
            !GetProcessTimes(process.get(), &created, &ended, &kernel, &user)) continue;
        Game game; game.pid = entry.th32ProcessID; game.start = millis(created);
        game.age = static_cast<double>(millis(clock) - game.start) / 1000.0;
        readCommandLine(game, detail::arguments(process.get()));
        if (auto title = titles.find(game.pid); title != titles.end()) readTitle(game, title->second);
        game.target = readTarget(config, game.pid, game.start);
        if (game.target) { game.minecraft = game.fabric = true; if (game.version.empty()) game.version = game.target->version; }
        if (game.minecraft) games.push_back(std::move(game));
    }
    std::sort(games.begin(), games.end(), [](const Game& a, const Game& b) { return a.start < b.start; });
    return games;
}
/** Looks for games in the background, about once a second. */
class GameScanner {
    std::filesystem::path config_, source_, mods_;
    mutable std::mutex mutex_;
    std::condition_variable wake_;
    Search found_;
    bool stop_ = false, again_ = false;
    std::thread worker_;
    void run() {
        std::unique_lock<std::mutex> lock(mutex_);
        while (!stop_) {
            auto mods = mods_; again_ = false; lock.unlock();
            Search next;
            try {
                next.fallback = inspectInstall(source_, mods); next.accent = menuAccent(mods.parent_path()); next.palette = gamePalette(mods.parent_path());
                for (auto& game : findGames(config_)) {
                    GameView view; view.game = std::move(game);
                    if (!view.game.folder.empty()) {
                        view.install = inspectInstall(source_, view.game.folder / L"mods"); view.accent = menuAccent(view.game.folder);
                        view.palette = gamePalette(view.game.folder);
                    }
                    decide(view); next.games.push_back(std::move(view));
                }
            } catch (const std::exception&) { /* A folder vanished mid-look. The next round sees it as it is. */ }
            lock.lock(); next.count = found_.count + 1; found_ = std::move(next);
            if (!again_) wake_.wait_for(lock, std::chrono::milliseconds(1000), [this] { return stop_ || again_; });
        }
    }
public:
    GameScanner(std::filesystem::path config, std::filesystem::path source, std::filesystem::path mods)
        : config_(std::move(config)), source_(std::move(source)), mods_(std::move(mods)), worker_([this] { run(); }) {}
    ~GameScanner() { { std::lock_guard<std::mutex> lock(mutex_); stop_ = true; } wake_.notify_all(); worker_.join(); }
    GameScanner(const GameScanner&) = delete;
    GameScanner& operator=(const GameScanner&) = delete;
    Search snapshot() const { std::lock_guard<std::mutex> lock(mutex_); return found_; }
    /** The folder to use while no game is running. */
    void fallback(std::filesystem::path mods) { { std::lock_guard<std::mutex> lock(mutex_); mods_ = std::move(mods); again_ = true; } wake_.notify_all(); }
    void refresh() { { std::lock_guard<std::mutex> lock(mutex_); again_ = true; } wake_.notify_all(); }
};
}