#pragma once
#include <windows.h>
#include <filesystem>
#include <fstream>
#include <map>
#include <stdexcept>
#include <string>
#include <vector>

namespace foundation {
struct Settings { unsigned short port; std::vector<unsigned char> token; };
inline std::string trim(const std::string& value) {
    auto first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return {};
    return value.substr(first, value.find_last_not_of(" \t\r\n") - first + 1);
}
inline bool isHex(const std::string& value) {
    return value.size() == 64 && value.find_first_not_of("0123456789abcdef") == std::string::npos;
}
inline std::vector<unsigned char> decodeHex(const std::string& value) {
    if (!isHex(value)) throw std::runtime_error("Expected 64 lowercase hex characters.");
    std::vector<unsigned char> result;
    for (size_t i = 0; i < value.size(); i += 2)
        result.push_back(static_cast<unsigned char>(std::stoul(value.substr(i, 2), nullptr, 16)));
    return result;
}
inline std::filesystem::path defaultConfig() {
    wchar_t local[32768];
    auto size = GetEnvironmentVariableW(L"LOCALAPPDATA", local, 32768);
    if (!size || size >= 32768) throw std::runtime_error("LOCALAPPDATA missing. Use --config <path>.");
    return std::filesystem::path(local) / L"InjectableClient" / L"client.properties";
}
inline Settings loadConfig(const std::filesystem::path& path) {
    std::ifstream in(path);
    if (!in) throw std::runtime_error("Configuration missing. Run scripts/init-config.ps1 first, or use --config <path>.");
    if (std::filesystem::file_size(path) > 4096) throw std::runtime_error("Configuration exceeds 4096 bytes.");
    std::map<std::string, std::string> values;
    std::string line;
    while (std::getline(in, line)) {
        line = trim(line);
        if (line.empty() || line.front() == '#') continue;
        auto eq = line.find('=');
        if (eq == std::string::npos || line.find('=', eq + 1) != std::string::npos)
            throw std::runtime_error("Invalid configuration line.");
        auto key = trim(line.substr(0, eq));
        if ((key != "port" && key != "token") || !values.emplace(key, trim(line.substr(eq + 1))).second)
            throw std::runtime_error("Unknown or duplicate configuration key.");
    }
    auto port = values["port"];
    if (port.empty() || port.size() > 5 || port.find_first_not_of("0123456789") != std::string::npos)
        throw std::runtime_error("port must be 1024 through 65535.");
    int number = std::stoi(port);
    if (number < 1024 || number > 65535) throw std::runtime_error("port must be 1024 through 65535.");
    return {static_cast<unsigned short>(number), decodeHex(values["token"])};
}
}
