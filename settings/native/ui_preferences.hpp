#pragma once
#include <windows.h>
#include <filesystem>
#include <fstream>
#include <map>
#include <stdexcept>
#include <string>

namespace foundation {
struct UiPreferences {
    static constexpr int unset = -32001;
    int x = unset, y = unset;
    /** Window size in unscaled pixels, or unset for the default. */
    int width = unset, height = unset;
    /** UTF-8. Empty means the standard folder. */
    std::string mods;
    /** Off by default: a live injection leaves no files. On, it also copies Foundation into the game's mods folder. */
    bool copyToMods = false;
};
inline UiPreferences loadUiPreferences(const std::filesystem::path& path) {
    UiPreferences result;
    std::error_code error;
    if (!std::filesystem::exists(path, error) || std::filesystem::file_size(path, error) > 4096 || error) return result;
    std::ifstream input(path);
    std::map<std::string, std::string> values;
    for (std::string line; std::getline(input, line);) {
        auto equal = line.find('=');
        if (equal != std::string::npos) values[line.substr(0, equal)] = line.substr(equal + 1);
    }
    auto number = [&](const char* key) {
        try { size_t used = 0; int value = std::stoi(values[key], &used);
            return used == values[key].size() && value >= -32000 && value <= 32000 ? value : UiPreferences::unset + 0;
        } catch (...) { return UiPreferences::unset + 0; }
    };
    // "left" and "top" are new names on purpose: the old wide window's position does not suit this one.
    result.x = number("left"); result.y = number("top"); result.mods = values["mods"];
    result.copyToMods = values["copyToMods"] == "1";
    result.width = number("width"); result.height = number("height");
    if (result.width < 300 || result.width > 4000 || result.height < 480 || result.height > 4000) result.width = result.height = UiPreferences::unset;
    RECT title{result.x, result.y, result.x + 200, result.y + 40};
    if (result.x == UiPreferences::unset || result.y == UiPreferences::unset || !MonitorFromRect(&title, MONITOR_DEFAULTTONULL))
        result.x = result.y = UiPreferences::unset;
    return result;
}
inline void saveUiPreferences(const std::filesystem::path& path, const UiPreferences& preferences) {
    std::filesystem::create_directories(path.parent_path());
    auto temporary = path; temporary += L".tmp";
    std::ofstream out(temporary, std::ios::trunc);
    if (!out) throw std::runtime_error("Cannot write interface preferences.");
    if (preferences.x != UiPreferences::unset) out << "left=" << preferences.x << "\ntop=" << preferences.y << '\n';
    if (!preferences.mods.empty() && preferences.mods.find('\n') == std::string::npos) out << "mods=" << preferences.mods << '\n';
    out << "copyToMods=" << (preferences.copyToMods ? 1 : 0) << '\n';
    if (preferences.width != UiPreferences::unset && preferences.height != UiPreferences::unset) out << "width=" << preferences.width << "\nheight=" << preferences.height << '\n';
    out.close();
    if (!out || !MoveFileExW(temporary.c_str(), path.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
        throw std::runtime_error("Could not save interface preferences. Check directory permissions.");
}
}