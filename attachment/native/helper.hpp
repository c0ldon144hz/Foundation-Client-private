#pragma once
#include <windows.h>
#include <atomic>
#include <chrono>
#include <filesystem>
#include <functional>
#include <fstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace foundation {
struct Target { std::string pid, start, instance, mode, version; };
inline std::wstring widen(const std::string& value) { return {value.begin(), value.end()}; }
inline std::vector<std::string> tabFields(const std::string& line) {
    std::vector<std::string> result;
    size_t pos = 0;
    while (true) {
        auto end = line.find('\t', pos);
        result.push_back(line.substr(pos, end == std::string::npos ? end : end - pos));
        if (end == std::string::npos) return result;
        pos = end + 1;
    }
}
inline std::filesystem::path distributionDirectory() {
    wchar_t path[32768];
    DWORD size = GetModuleFileNameW(nullptr, path, 32768);
    if (!size || size >= 32768) throw std::runtime_error("Cannot locate frontend distribution directory.");
    return std::filesystem::path(path).parent_path();
}
inline std::filesystem::path consoleJava(std::filesystem::path executable) {
    if (_wcsicmp(executable.filename().c_str(), L"javaw.exe") == 0) {
        auto console = executable.parent_path() / L"java.exe";
        if (std::filesystem::exists(console)) executable = console;
    }
    return executable;
}
inline bool isFullJdk21(const std::filesystem::path& executable) {
    auto home = executable.parent_path().parent_path();
    std::error_code error;
    if (!std::filesystem::is_regular_file(executable, error) || error ||
        !std::filesystem::is_regular_file(home / L"bin/javac.exe", error) || error ||
        !std::filesystem::is_regular_file(home / L"jmods/jdk.attach.jmod", error) || error) return false;
    auto release = home / L"release";
    if (std::filesystem::file_size(release, error) > 32768 || error) return false;
    std::ifstream file(release);
    for (std::string line; std::getline(file, line);) {
        constexpr const char* prefix = "JAVA_VERSION=\"21";
        if (line.rfind(prefix, 0) == 0 && line.size() > 16 &&
            (line[16] == '.' || line[16] == '"' || line[16] == '-')) return true;
    }
    return false;
}
inline std::filesystem::path discoverJava() {
    wchar_t home[32768];
    DWORD size = GetEnvironmentVariableW(L"JAVA_HOME", home, 32768);
    if (size && size < 32768 && isFullJdk21(std::filesystem::path(home) / L"bin/java.exe"))
        return std::filesystem::path(home) / L"bin/java.exe";
    size = GetEnvironmentVariableW(L"ProgramFiles", home, 32768);
    if (size && size < 32768) {
        for (const wchar_t* vendor : {L"Java", L"Eclipse Adoptium", L"Microsoft"}) {
            std::error_code ec;
            for (const auto& entry : std::filesystem::directory_iterator(std::filesystem::path(home) / vendor, ec)) {
                auto candidate = entry.path() / L"bin/java.exe";
                if (isFullJdk21(candidate)) return candidate;
            }
        }
    }
    return {};
}
// Windows CRT quoting, including embedded quotes and backslashes before a closing quote.
inline std::wstring quoteArgument(const std::wstring& arg) {
    std::wstring out = L"\"";
    size_t slashes = 0;
    for (wchar_t c : arg) {
        if (c == L'\\') { ++slashes; continue; }
        out.append(slashes * (c == L'"' ? 2 : 1), L'\\');
        slashes = 0;
        if (c == L'"') out += L'\\';
        out += c;
    }
    out.append(slashes * 2, L'\\');
    return out + L'"';
}
class Handle {
    HANDLE value_ = nullptr;
public:
    explicit Handle(HANDLE value = nullptr) : value_(value) {}
    ~Handle() { if (value_ && value_ != INVALID_HANDLE_VALUE) CloseHandle(value_); }
    Handle(const Handle&) = delete;
    Handle& operator=(const Handle&) = delete;
    HANDLE get() const { return value_; }
    void close() { if (value_ && value_ != INVALID_HANDLE_VALUE) CloseHandle(value_); value_ = nullptr; }
};
using HelperEvent = std::function<void(const std::vector<std::string>&)>;
inline std::vector<Target> runHelper(const std::filesystem::path& java,
    const std::vector<std::wstring>& arguments, std::atomic<bool>& cancel, const HelperEvent& onEvent,
    const Target* expected = nullptr, int seconds = 20) {
    auto executable = consoleJava(java);
    if (java.empty() || !std::filesystem::exists(executable))
        throw std::runtime_error("JDK not found. Select a full JDK 21 java.exe or set JAVA_HOME.");
    if (!isFullJdk21(executable))
        throw std::runtime_error("Selected Java is not a full JDK 21 with the Attach API. Choose JDK 21 bin/java.exe; bundled game runtimes usually omit jdk.attach.");
    auto directory = distributionDirectory();
    auto helper = directory / L"foundation-attach-helper.jar";
    if (!std::filesystem::exists(helper) || !std::filesystem::exists(directory / L"foundation-agent.jar"))
        throw std::runtime_error("Helper or agent JAR missing. Keep both JARs next to the frontend executable.");
    std::wstring command = quoteArgument(executable.wstring()) + L" --add-modules jdk.attach -jar " + quoteArgument(helper.wstring());
    for (const auto& arg : arguments) command += L" " + quoteArgument(arg);
    SECURITY_ATTRIBUTES security{sizeof(security), nullptr, TRUE};
    HANDLE rawRead = nullptr, rawWrite = nullptr;
    if (!CreatePipe(&rawRead, &rawWrite, &security, 0)) throw std::runtime_error("Cannot create helper output pipe.");
    Handle read(rawRead);
    Handle output(rawWrite);
    SetHandleInformation(rawRead, HANDLE_FLAG_INHERIT, 0);
    HANDLE rawInputRead = nullptr, rawInputWrite = nullptr;
    if (!CreatePipe(&rawInputRead, &rawInputWrite, &security, 0)) throw std::runtime_error("Cannot create helper cancellation pipe.");
    Handle cancelPipe(rawInputWrite);
    SetHandleInformation(rawInputWrite, HANDLE_FLAG_INHERIT, 0);
    PROCESS_INFORMATION process{};
    {
        Handle input(rawInputRead);
        STARTUPINFOW startup{};
        startup.cb = sizeof(startup); startup.dwFlags = STARTF_USESTDHANDLES;
        startup.hStdInput = input.get(); startup.hStdOutput = rawWrite; startup.hStdError = rawWrite;
        if (!CreateProcessW(executable.c_str(), command.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW, nullptr,
                directory.c_str(), &startup, &process))
            throw std::runtime_error("Cannot launch Java helper. Select a full JDK 21 installation.");
    }
    output.close();
    Handle child(process.hProcess), thread(process.hThread);
    std::vector<Target> targets;
    std::string pending, failure;
    bool ready = false;
    bool cancelling = false;
    size_t total = 0;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(seconds);
    try {
        while (true) {
            if (cancel && !cancelling) {
                DWORD sent = 0; WriteFile(cancelPipe.get(), "CANCEL\n", 7, &sent, nullptr);
                cancelling = true;
                deadline = std::chrono::steady_clock::now() + std::chrono::seconds(3);
            }
            if (std::chrono::steady_clock::now() >= deadline)
                throw std::runtime_error("Helper timed out. Check JVM permissions and responsiveness; refresh before retrying. Agent loading may have completed.");
            DWORD available = 0;
            if (PeekNamedPipe(read.get(), nullptr, 0, nullptr, &available, nullptr) && available) {
                char buffer[1024]; DWORD received = 0;
                DWORD chunk = available < sizeof(buffer) ? available : static_cast<DWORD>(sizeof(buffer));
                if (ReadFile(read.get(), buffer, chunk, &received, nullptr)) {
                    total += received;
                    if (total > 65536) throw std::runtime_error("Helper output exceeded its limit.");
                    pending.append(buffer, received);
                    size_t end;
                    while ((end = pending.find('\n')) != std::string::npos) {
                        std::string line = pending.substr(0, end);
                        pending.erase(0, end + 1);
                        if (!line.empty() && line.back() == '\r') line.pop_back();
                        auto parts = tabFields(line);
                        if (parts.size() == 6 && parts[0] == "JVM" && targets.size() < 50)
                            targets.push_back({parts[1], parts[2], parts[3], parts[4], parts[5]});
                        else if (parts.size() == 3 && parts[0] == "ERROR") failure = parts[1] + ": " + parts[2];
                        else if (parts.size() == 3 && parts[0] == "STATUS") onEvent(parts);
                        else if (parts.size() == 4 && parts[0] == "READY" && expected &&
                            parts[1] == expected->pid && (expected->instance.empty() || parts[2] == expected->instance)) ready = true;
                    }
                }
            } else if (WaitForSingleObject(child.get(), 0) == WAIT_OBJECT_0) break;
            std::this_thread::sleep_for(std::chrono::milliseconds(30));
        }
        DWORD exit = 1; GetExitCodeProcess(child.get(), &exit);
        if (!failure.empty()) throw std::runtime_error(failure);
        if (cancelling) throw std::runtime_error("Operation cancelled. Target JVM remains running; refresh before retrying.");
        if (exit != 0) throw std::runtime_error("Java helper failed. Select JDK 21 with jdk.attach and check file permissions.");
        if (expected && !ready) throw std::runtime_error("Helper exited without authenticated readiness for the selected JVM.");
    } catch (...) {
        // Terminate only our short-lived helper if it cannot finish. Never terminate the target.
        if (WaitForSingleObject(child.get(), 0) != WAIT_OBJECT_0) {
            TerminateProcess(child.get(), 1); WaitForSingleObject(child.get(), 2000);
        }
        throw;
    }
    return targets;
}
}
