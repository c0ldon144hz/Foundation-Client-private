#include "client_state.hpp"
#include "ui_preferences.hpp"
#include "installer.hpp"
#include "games.hpp"
#include <iostream>
#include <fstream>

using namespace foundation;
namespace {
int passed = 0;
void check(bool condition, const char* name) {
    if (!condition) throw std::runtime_error(name);
    std::cout << "PASS " << name << '\n'; ++passed;
}
template<class Predicate> void waitFor(Predicate predicate) {
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(6);
    while (!predicate()) { if (std::chrono::steady_clock::now() > deadline) throw std::runtime_error("Controller operation timed out"); std::this_thread::sleep_for(std::chrono::milliseconds(10)); }
}
void put(const std::filesystem::path& file, const std::string& text) { std::ofstream out(file, std::ios::binary); out << text; }
std::string get(const std::filesystem::path& file) {
    std::ifstream in(file, std::ios::binary); return {std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>()};
}
void installerChecks(const std::filesystem::path& parent) {
    auto root = parent / (L"native-install-fixture-" + std::to_wstring(GetCurrentProcessId()));
    if (!std::filesystem::create_directory(root)) throw std::runtime_error("Install fixture path already exists");
    auto app = root / L"app", mods = root / L"mods";
    std::filesystem::create_directory(app);
    check(gameJarVersion(L"foundation-game-0.17.1.jar") == Version{0, 17, 1} && !gameJarVersion(L"foundation-game-0.6.0-fixed.jar") &&
        !gameJarVersion(L"foundation-game-0.17.jar") && !gameJarVersion(L"foundation-game-0.17.1-smoke.jar"), "only release game JAR names are accepted");
    check(!inspectInstall(app, mods).possible, "missing app files are reported");
    put(app / L"foundation-game-0.9.1.jar", "old"); put(app / L"foundation-game-0.17.1.jar", "new"); put(app / L"foundation-agent.jar", "agent two");
    check(newestGameJar(app).filename() == L"foundation-game-0.17.1.jar", "0.17.1 is newer than 0.9.1");
    check(!inspectInstall(app, mods).possible, "missing mods folder is reported");
    std::filesystem::create_directory(mods);
    check(!inspectInstall(app, mods).possible, "missing Fabric API is reported");
    put(mods / L"fabric-api-0.141.3+1.21.11.jar", "api"); put(mods / L"Other-1.0.0.jar", "other"); put(mods / L"foundation-agent.jar", "agent one");
    put(mods / L"foundation-game-0.16.2.jar", "older");
    check(inspectInstall(app, mods).possible && !inspectInstall(app, mods).ready, "an older install is offered an update");
    {
        // Without delete sharing, the way Java holds a loaded JAR.
        Handle held(CreateFileW((mods / L"foundation-agent.jar").c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING, 0, nullptr));
        bool refused = false;
        try { installFoundation(app, mods); } catch (const std::exception& e) { refused = std::string(e.what()).find("Close Minecraft") != std::string::npos; }
        check(refused && get(mods / L"foundation-game-0.16.2.jar") == "older" && get(mods / L"foundation-agent.jar") == "agent one" &&
            !std::filesystem::exists(mods / L"foundation-game-0.17.1.jar") && !std::filesystem::exists(mods / L"foundation-game.part") &&
            !std::filesystem::exists(mods / L"foundation-agent.part"), "a running game blocks the install and leaves everything as it was");
    }
    installFoundation(app, mods);
    check(inspectInstall(app, mods).ready && installedGameJars(mods).size() == 1 && get(mods / L"foundation-game-0.17.1.jar") == "new" &&
        get(mods / L"foundation-agent.jar") == "agent two", "install leaves exactly one current game mod and agent");
    check(get(mods / L"foundation-game-0.16.2.jar.disabled") == "older" && get(mods / L"foundation-agent.jar.disabled") == "agent one" &&
        get(mods / L"Other-1.0.0.jar") == "other", "older copies are kept disabled and other mods are untouched");
    std::filesystem::remove_all(root);
}
GameView seen(std::vector<std::wstring> args, const wchar_t* title, double age = 100, bool possible = true, bool ready = true) {
    GameView view; readCommandLine(view.game, args); readTitle(view.game, title); view.game.age = age;
    view.install.possible = possible; view.install.ready = view.install.installed = ready; decide(view); return view;
}
void gameChecks(const std::filesystem::path& parent) {
    check(gameVersion(L"fabric-loader-0.19.3-1.21.11") == "1.21.11" && gameVersion(L"1.21.11-0.18.4") == "1.21.11" && gameVersion(L"26.1.2") == "26.1.2" &&
        gameVersion(L"release").empty(), "game versions are read from launcher version names");
    const std::wstring knot = L"net.fabricmc.loader.impl.launch.knot.KnotClient", dir = L"--gameDir", version = L"--version";
    auto official = seen({L"-Dminecraft.launcher.brand=minecraft-launcher", knot, L"--accessToken", L"--gameDir", dir, L"C:\\Games\\mc", version, L"fabric-loader-0.19.3-1.21.11"}, L"Minecraft* 1.21.11");
    check(official.game.launcher == "Minecraft Launcher" && official.game.folder == L"C:\\Games\\mc" && official.game.place == "Main menu", "official launcher game is recognized and its sign-in token is skipped");
    check(seen({knot, dir, L"C:\\Games\\mc", version, L"1.21.11"}, L"", 5).phase == Phase::Starting && official.phase == Phase::Ready && reach(official).instance.empty(), "an open game is starting, then ready for a live load");
    auto modrinth = seen({L"com.modrinth.theseus.MinecraftLaunch", knot, dir, L"C:\\Users\\a\\AppData\\Roaming\\ModrinthApp\\profiles\\Crystal Pvp (1)", version, L"1.21.11"}, L"Minecraft* 1.21.11 - Multiplayer (3rd-party Server)", 100, true, false);
    check(modrinth.game.launcher == "Modrinth" && modrinth.game.place == "Multiplayer" && modrinth.phase == Phase::Ready && reach(modrinth).instance.empty(), "open Modrinth game without Foundation is ready with no restart");
    check(seen({L"net.minecraft.client.main.Main", dir, L"C:\\mc", version, L"1.21.11"}, L"Minecraft 1.21.11").phase == Phase::Unsupported, "a game without Fabric is not supported");
    auto other = seen({knot, dir, L"C:\\mc", version, L"26.1.2"}, L"Minecraft* 26.1.2 - Singleplayer");
    check(other.phase == Phase::Unsupported && other.reason.find("26.1.2") != std::string::npos, "other versions say which version they are");
    check(seen({L"com.moonsworth.lunar.genesis.Genesis"}, L"Lunar Client 1.21.11").phase == Phase::Unsupported, "Lunar Client is not supported");
    check(!seen({L"net.minecraft.server.Main"}, L"Minecraft server").game.minecraft && !seen({L"-jar", L"tool.jar"}, L"Tool").game.minecraft, "servers and other Java programs are ignored");
    GameView ready = official; ready.game.target = Target{"1", "2", "id", "FABRIC", "1.21.11"}; decide(ready);
    check(ready.phase == Phase::Ready && reach(ready).instance == "id", "a game that started with Foundation is reached through its own agent");
    ready.install.installed = ready.install.ready = false;
    check(reach(ready).instance.empty(), "a game with only an older agent gets a live load");
    GameView bare = official; bare.install.possible = bare.install.installed = bare.install.ready = false; bare.install.message = "Fabric API is missing"; decide(bare);
    check(bare.phase == Phase::Unsupported, "a game without Fabric API is not supported");
    auto root = parent / (L"native-games-fixture-" + std::to_wstring(GetCurrentProcessId()));
    std::filesystem::create_directories(root / L"config/foundation-game"); std::filesystem::create_directories(root / L"instances");
    put(root / L"config/foundation-game/settings.json", "{\n  \"menuCompact\": false,\n  \"menuAccent\": \"MINT\"\n}");
    check(menuAccent(root) == 3 && menuAccent(root / L"missing") == 0, "the menu's accent color is followed");
    const std::string note = "pid=77\nstart=1234\ninstance=01234567-89ab-cdef-0123-456789abcdef\nmode=FABRIC\nversion=1.21.11\n";
    put(root / L"instances/77.properties", note);
    check(readTarget(root / L"client.properties", 77, 1234).has_value() && !readTarget(root / L"client.properties", 77, 1235) &&
        !readTarget(root / L"client.properties", 78, 1234), "a game's note only counts for that exact process");
    std::filesystem::remove_all(root);
}
ModuleState monitor(const ClientSnapshot& state) {
    for (const auto& module : state.modules) if (module.id == "monitor") return module;
    throw std::runtime_error("Monitor state absent");
}
}
int main(int argc, char** argv) {
    try {
        if (argc != 2) throw std::runtime_error("Supply the temporary test configuration path");
        std::filesystem::path config = argv[1];
        auto jdkFixture = config.parent_path() / (L"native-jdk-fixture-" + std::to_wstring(GetCurrentProcessId()));
        if (!std::filesystem::create_directory(jdkFixture)) throw std::runtime_error("JDK fixture path already exists");
        std::filesystem::create_directory(jdkFixture / L"bin");
        { std::ofstream java(jdkFixture / L"bin/java.exe"); java << "test metadata only"; }
        { std::ofstream javaw(jdkFixture / L"bin/javaw.exe"); javaw << "test metadata only"; }
        check(!isFullJdk21(jdkFixture / L"bin/java.exe"), "bundled JRE rejected before starting attach helper");
        { std::ofstream compiler(jdkFixture / L"bin/javac.exe"); compiler << "test metadata only"; }
        check(!isFullJdk21(jdkFixture / L"bin/java.exe"), "JDK missing Attach API is rejected");
        std::filesystem::create_directory(jdkFixture / L"jmods");
        { std::ofstream module(jdkFixture / L"jmods/jdk.attach.jmod"); module << "test metadata only"; }
        { std::ofstream release(jdkFixture / L"release"); release << "JAVA_VERSION=\"25.0.1\"\n"; }
        check(!isFullJdk21(jdkFixture / L"bin/java.exe"), "unsupported JDK major version rejected");
        { std::ofstream release(jdkFixture / L"release"); release << "JAVA_VERSION=\"211.0.1\"\n"; }
        check(!isFullJdk21(jdkFixture / L"bin/java.exe"), "JDK major version match requires a complete number");
        { std::ofstream release(jdkFixture / L"release"); release << "JAVA_VERSION=\"21.0.11\"\n"; }
        check(isFullJdk21(jdkFixture / L"bin/java.exe"), "full JDK 21 metadata accepted");
        check(consoleJava(jdkFixture / L"bin/javaw.exe") == jdkFixture / L"bin/java.exe", "javaw selection uses console Java for helper diagnostics");
        if (jdkFixture.parent_path() != config.parent_path() || jdkFixture.filename().wstring().rfind(L"native-jdk-fixture-", 0) != 0)
            throw std::runtime_error("Unexpected fixture cleanup path");
        std::filesystem::remove_all(jdkFixture);
        installerChecks(config.parent_path());
        auto preferencesPath = config.parent_path() / L"native-ui-test.properties";
        UiPreferences preferences; preferences.x = 140; preferences.y = 90; preferences.mods = "C:\\Games\\mods"; preferences.copyToMods = true;
        saveUiPreferences(preferencesPath, preferences);
        auto loaded = loadUiPreferences(preferencesPath);
        check(loaded.x == 140 && loaded.y == 90 && loaded.mods == "C:\\Games\\mods" && loaded.copyToMods, "window position, mods folder and copy setting round-trip through preferences");
        check(!loadUiPreferences(config.parent_path() / L"no-such-prefs.properties").copyToMods, "the mods-folder copy is off by default");
        { std::ofstream corrupt(preferencesPath); corrupt << "left=invalid\ntop=5\nwidth=1120\n"; }
        loaded = loadUiPreferences(preferencesPath);
        check(loaded.x == UiPreferences::unset && loaded.y == UiPreferences::unset, "corrupt or old preferences fall back to a centered window");
        gameChecks(config.parent_path());
        bool refused = false;
        try { saveUiPreferences(config / L"ui.properties", preferences); } catch (const std::exception&) { refused = true; }
        check(refused, "unwritable preferences report failure without success");
        std::filesystem::remove(preferencesPath);
        ClientController client(config); client.connect({});
        waitFor([&] { return client.snapshot().connected || client.idle(); });
        auto initial = client.snapshot();
        check(initial.connected && initial.modules.size() == 2, "controller publishes Ready only after authenticated module snapshot");
        auto original = monitor(initial);
        check(client.change(original, "enabled", original.enabled ? "0" : "1"), "controller queues a setting request");
        auto pending = client.snapshot();
        check(!pending.pending || monitor(pending).enabled == original.enabled, "pending edit preserves last confirmed toggle value");
        waitFor([&] { return !client.snapshot().pending; });
        auto confirmed = monitor(client.snapshot());
        check(confirmed.enabled != original.enabled && confirmed.revision == original.revision + 1, "controller updates state only on matching ACK");
        client.change(confirmed, "value", "9000"); waitFor([&] { return !client.snapshot().pending; });
        auto rejected = client.snapshot();
        check(rejected.connected && !rejected.error.empty() && monitor(rejected).value == confirmed.value && monitor(rejected).revision == confirmed.revision,
            "rejected edit preserves values and connection with clear error");
        client.change(original, "choice", "detailed"); waitFor([&] { return !client.snapshot().pending; });
        check(client.snapshot().error.find("Refreshed") != std::string::npos, "stale revision refreshes state and asks for retry");
        auto current = monitor(client.snapshot()); client.change(current, "enabled", original.enabled ? "1" : "0");
        waitFor([&] { return !client.snapshot().pending; });
        check(client.snapshot().error.empty(), "successful confirmed retry clears setting error");
        client.disconnect(); waitFor([&] { return client.idle(); });
        check(!client.snapshot().connected && !client.change(confirmed, "enabled", "1"), "disconnected controls cannot queue remote changes");
        std::cout << "All " << passed << " native state and preference checks passed.\n"; return 0;
    } catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 1; }
}
