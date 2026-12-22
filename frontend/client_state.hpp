#pragma once
#include "modules.hpp"
#include "helper.hpp"
#include "games.hpp"
#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <optional>
#include <thread>

namespace foundation {
struct SettingCommand { std::string request, module, field, value; std::uint64_t revision; };
struct ClientSnapshot {
    std::string status = "Disconnected", detail, mode, error, settingMessage;
    bool connected = false, busy = false, pending = false;
    double latencyMs = 0;
    /** The game this session is for, or empty. */
    std::string pid;
    std::vector<ModuleState> modules;
    std::vector<AgentEvent> events;
    AgentStats stats;
    std::deque<std::string> diagnostics;
};
class ClientController {
    std::filesystem::path config_;
    mutable std::mutex mutex_;
    std::condition_variable wake_;
    ClientSnapshot state_;
    std::optional<SettingCommand> command_;
    std::atomic<bool> stop_{false}, done_{true};
    std::thread worker_;
    std::uint64_t request_ = 0;
    void logLocked(const std::string& text) {
        SYSTEMTIME time{}; GetLocalTime(&time); char stamp[24];
        snprintf(stamp, sizeof(stamp), "[%02u:%02u:%02u] ", time.wHour, time.wMinute, time.wSecond);
        state_.diagnostics.push_back(stamp + text);
        while (state_.diagnostics.size() > 120) state_.diagnostics.pop_front();
    }
    void status(const std::string& title, const std::string& detail, bool connected, bool busy, bool error = false) {
        std::lock_guard<std::mutex> lock(mutex_);
        state_.status = title; state_.detail = detail; state_.connected = connected; state_.busy = busy;
        if (error) state_.error = detail;
        logLocked(title + ": " + detail);
    }
    void helperEvent(const std::vector<std::string>& event) { status(event[1], event[2], false, true); }
    /** After an injection the menu opens on its own as soon as the player is in a world with no screen open. */
    bool menuWanted_ = false;
    void openMenu(Connection& connection, bool resume = false) {
        connection.write(resume ? "RESUME 1" : "MENU 1");
        std::string reply, message;
        try { reply = connection.read(); }
        catch (const std::exception& e) {
            // Agents from before the menu command end the session instead of answering.
            if (std::string(e.what()).find("(COMMAND)") == std::string::npos) throw;
            throw std::runtime_error("This Minecraft has an older agent. Close Minecraft, click Install Foundation, start it again, then inject.");
        }
        if (reply == "MENU 1 STOPPED") message = "Foundation is paused. Click Activate.";
        else if (resume && reply == "MENU 1 BUSY") message = "Close the current screen and click Activate again.";
        else if (resume && reply == "MENU 1 JOIN") message = "Join a world first, then click Activate.";
        else if (reply == "MENU 1 OPEN") message = "Foundation is open in Minecraft. Use your Menu key to reopen it.";
        else if (reply == "MENU 1 JOIN") message = "Foundation is loaded. Its menu opens by itself when you join a world.";
        else if (reply == "MENU 1 BUSY") message = "Foundation is loaded. Go back to the game and its menu opens by itself.";
        else if (reply == "MENU 1 UNAVAILABLE") throw std::runtime_error("Foundation is not in this Minecraft yet. Close Minecraft, click Install Foundation, start it again, then inject.");
        else throw std::runtime_error("Menu request unsupported. Update the Foundation agent and reconnect.");
        menuWanted_ = !resume && (reply == "MENU 1 JOIN" || reply == "MENU 1 BUSY");
        std::lock_guard<std::mutex> lock(mutex_);
        if (state_.detail != message) logLocked(message);
        state_.detail = message;
        if (command_ && command_->module == "@menu") { state_.pending = false; command_.reset(); }
    }
    void processSetting(Connection& connection, const SettingCommand& command) {
        if (command.module == "@menu") { openMenu(connection, command.field == "resume"); return; }
        connection.write("SET 1 " + command.request + " " + command.module + " " + std::to_string(command.revision) + " " + command.field + " " + command.value);
        auto reply = fields(connection.read());
        if (reply.size() == 4 && reply[0] == "REJECT" && reply[1] == "1" && reply[2] == command.request) {
            auto fresh = readModules(connection);
            std::lock_guard<std::mutex> lock(mutex_);
            state_.modules = std::move(fresh);
            state_.pending = false; command_.reset();
            std::string reason = reply[3] == "CONFLICT" ? "Settings changed in the client. Refreshed; try again." :
                reply[3] == "KEY_CONFLICT" ? "That shortcut belongs to another module. Choose a different key." :
                "Client rejected the change (" + reply[3] + "). Check the value and try again.";
            state_.settingMessage = reason; state_.error = reason; logLocked(reason);
            return;
        }
        if (reply.size() != 9 || reply[0] != "ACK" || reply[1] != "1" || reply[2] != command.request)
            throw std::runtime_error("Setting acknowledgement mismatch. Reconnect to synchronize settings.");
        auto confirmed = parseModule(reply, 3);
        if (confirmed.id != command.module || confirmed.revision != command.revision + 1)
            throw std::runtime_error("Agent returned an unexpected setting revision. Reconnect to synchronize.");
        std::lock_guard<std::mutex> lock(mutex_);
        for (auto& module : state_.modules) if (module.id == confirmed.id) module = confirmed;
        command_.reset(); state_.pending = false; state_.error.clear(); state_.settingMessage = "Change confirmed by client.";
        logLocked("Confirmed " + command.module + ": " + command.field + " = " + command.value);
    }
    /** Gets Foundation listening in the selected game. Without an instance, the agent and the mod both go in now. */
    void reach(Target& target, const std::filesystem::path& java) {
        auto report = [this](const auto& event) { helperEvent(event); };
        auto folder = distributionDirectory();
        if (!target.instance.empty()) {
            runHelper(java, {L"attach", widen(target.pid), widen(target.start), widen(target.instance), config_.wstring(), folder.wstring()}, stop_, report, &target);
            return;
        }
        runHelper(java, {L"live", widen(target.pid), widen(target.start), config_.wstring(), folder.wstring(), newestGameJar(folder).wstring()}, stop_, report, &target, 45);
        auto loaded = readTarget(config_, static_cast<DWORD>(std::stoul(target.pid)), std::stoull(target.start));
        if (!loaded) throw std::runtime_error("The game loaded Foundation but did not confirm it. Try again.");
        target = *loaded;
    }
    void session(bool attach, Target target, std::filesystem::path java, bool activate) {
        menuWanted_ = false;
        try {
            auto settings = loadConfig(config_);
            if (attach) {
                try { reach(target, java); }
                catch (const std::exception& e) {
                    // Another game of ours may still hold the connection, for example after this app was closed by force.
                    if (stop_ || std::string(e.what()).find("INITIALIZATION") == std::string::npos) throw;
                    { Winsock winsock; Connection other; other.connect(settings.port); other.authenticate(settings); other.release(); }
                    Sleep(300); reach(target, java);
                }
            }            if (stop_) throw std::runtime_error("Operation cancelled. Refresh before retrying.");
            Winsock winsock; Connection connection;
            status("Connecting", "Opening the local client connection...", false, true);
            connection.connect(settings.port);
            status("Authenticating", "Verifying client identity and connection protocol...", false, true);
            auto mode = connection.authenticate(settings);
            if (attach) connection.verifyIdentity(target.pid, target.instance);
            if (activate) {
                connection.write("IDENTITY 1");
                auto id = fields(connection.read());
                if (mode != "FABRIC" || id.size()!=4 || id[0]!="IDENTITY" || id[1]!="1" || id[2]!=target.pid)
                    throw std::runtime_error("Select the Minecraft instance running Foundation.");
            }
            auto modules = readModules(connection);
            auto stats = readStats(connection);
            auto events = readEvents(connection);
            {
                std::lock_guard<std::mutex> lock(mutex_);
                state_.mode = mode; state_.modules = std::move(modules); state_.stats = stats; state_.events = std::move(events);
            }
            if ((activate || attach) && mode == "FABRIC") {
                openMenu(connection, activate);
                std::lock_guard<std::mutex> lock(mutex_);
                state_.status = "Ready"; state_.connected = true;
            } else status("Ready", mode == "FABRIC" ? "Fabric / Minecraft 1.21.11" : "Standalone test - Minecraft is not loaded", true, true);
            auto nextPing = std::chrono::steady_clock::now();
            auto nextSnapshot = nextPing, nextMenu = nextPing + std::chrono::seconds(1);
            while (!stop_) {
                std::optional<SettingCommand> command;
                int interval = 1000; bool monitoring = false;
                {
                    std::lock_guard<std::mutex> lock(mutex_); command = command_;
                    for (const auto& module : state_.modules) if (module.id == "monitor") { interval = module.value; monitoring = module.enabled; }
                }
                if (command) processSetting(connection, *command);
                auto now = std::chrono::steady_clock::now();
                if (now >= nextPing) {
                    auto before = std::chrono::steady_clock::now(); connection.ping();
                    double elapsed = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - before).count();
                    { std::lock_guard<std::mutex> lock(mutex_); state_.latencyMs = monitoring ? elapsed : 0; }
                    nextPing = now + std::chrono::milliseconds(monitoring ? interval : 1000);
                }
                if (menuWanted_ && now >= nextMenu) {
                    openMenu(connection); nextMenu = std::chrono::steady_clock::now() + std::chrono::seconds(1);
                }
                if (now >= nextSnapshot) {
                    auto fresh = readModules(connection); auto freshStats = readStats(connection); auto freshEvents = readEvents(connection);
                    { std::lock_guard<std::mutex> lock(mutex_); state_.modules = std::move(fresh); state_.stats = freshStats; state_.events = std::move(freshEvents); }
                    nextSnapshot = now + std::chrono::seconds(2);
                }
                std::unique_lock<std::mutex> lock(mutex_);
                wake_.wait_for(lock, std::chrono::milliseconds(40), [this] { return stop_.load() || command_.has_value(); });
            }
            if (attach) connection.release();
            else connection.goodbye();
            status("Disconnected", "Disconnected. Click Activate to reconnect.", false, false);
        } catch (const std::exception& e) { status(stop_ ? "Disconnected" : "Connection error", e.what(), false, false, !stop_); }
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (state_.pending) state_.settingMessage = "Change was not confirmed. Reconnect to read the current value.";
            state_.pending = false; command_.reset();
        }
        done_ = true;
    }
    bool prepare() {
        if (!done_) return false;
        if (worker_.joinable()) worker_.join();
        stop_ = false; done_ = false;
        std::lock_guard<std::mutex> lock(mutex_); state_.error.clear(); state_.settingMessage.clear(); state_.mode.clear();
        return true;
    }
public:
    explicit ClientController(std::filesystem::path config) : config_(std::move(config)) {}
    ~ClientController() { shutdown(); }
    ClientController(const ClientController&) = delete;
    ClientController& operator=(const ClientController&) = delete;
    ClientSnapshot snapshot() const { std::lock_guard<std::mutex> lock(mutex_); return state_; }
    bool idle() const { return done_; }
    const std::filesystem::path& config() const { return config_; }
    void connect(std::filesystem::path java, const std::optional<Target>& target = std::nullopt) {
        if (!prepare()) return;
        { std::lock_guard<std::mutex> lock(mutex_); state_.pid = target ? target->pid : std::string(); }
        status(target ? "Attaching" : "Connecting", "Loading local connection settings...", false, true);
        worker_ = std::thread(&ClientController::session, this, target.has_value(), target.value_or(Target{}), std::move(java), false);
    }
    void activate(std::string pid) {
        if (!prepare()) return;
        Target target{};
        target.pid = pid;
        { std::lock_guard<std::mutex> lock(mutex_); state_.pid = pid; }
        status("Connecting", "Waiting for the Fabric component...", false, true);
        worker_ = std::thread(&ClientController::session, this, false, target, std::filesystem::path{}, true);
    }
    void requestMenu(bool resume = false) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!state_.connected || state_.pending || state_.mode != "FABRIC") return;
        state_.pending = true; state_.detail = "Waiting for Minecraft...";
        command_ = SettingCommand{"", "@menu", resume ? "resume" : "", "", 0};
        wake_.notify_all();
    }
    bool change(const ModuleState& module, const std::string& field, const std::string& value) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!state_.connected || state_.pending) return false;
        command_ = SettingCommand{std::to_string(++request_), module.id, field, value, module.revision};
        state_.pending = true; state_.error.clear(); state_.settingMessage = "Applying change - waiting for client confirmation...";
        logLocked("Pending " + module.id + ": " + field + " = " + value); wake_.notify_all();
        return true;
    }
    void disconnect() { stop_ = true; wake_.notify_all(); }
    void shutdown() { disconnect(); if (worker_.joinable()) worker_.join(); }
};
}
