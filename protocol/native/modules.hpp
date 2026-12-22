#pragma once
#include "connection.hpp"
#include <algorithm>
#include <cstdint>
#include <vector>

namespace foundation {
struct ModuleState {
    std::string id;
    std::uint64_t revision = 0;
    bool enabled = false;
    int value = 0;
    std::string choice, keybind;
};
struct ModuleDefinition {
    const char *id, *name, *category, *description, *numberLabel, *numberHelp, *firstChoice, *secondChoice;
    int minimum, maximum;
};
inline const std::vector<ModuleDefinition>& moduleDefinitions() {
    static const std::vector<ModuleDefinition> definitions{
        {"monitor", "Connection monitor", "Connection", "Track your connection latency and heartbeat activity.",
         "Sample interval", "Controls how often this frontend samples the connected client. The keepalive stays active when monitoring is off.",
         "compact", "detailed", 250, 2000},
        {"activity-log", "Activity log", "Diagnostics", "Keep a bounded history of connection and setting events in the client.",
         "History capacity", "Maximum number of events retained for this client session. Verbose detail also records heartbeats.",
         "normal", "verbose", 10, 100}
    };
    return definitions;
}
inline std::uint64_t unsignedNumber(const std::string& text, std::uint64_t maximum = 1000000000000ULL) {
    if (text.empty() || text.size() > 13 || text.find_first_not_of("0123456789") != std::string::npos)
        throw std::runtime_error("Invalid numeric value from agent.");
    auto value = std::stoull(text);
    if (value > maximum) throw std::runtime_error("Agent numeric value exceeds its limit.");
    return value;
}
inline ModuleState parseModule(const std::vector<std::string>& parts, size_t offset) {
    if (parts.size() != offset + 6) throw std::runtime_error("Invalid module state frame. Rebuild both components.");
    const auto& definitions = moduleDefinitions();
    auto def = std::find_if(definitions.begin(), definitions.end(), [&](const auto& d) { return parts[offset] == d.id; });
    if (def == definitions.end()) throw std::runtime_error("Unsupported agent module.");
    if (parts[offset + 2] != "0" && parts[offset + 2] != "1") throw std::runtime_error("Invalid module toggle.");
    auto number = unsignedNumber(parts[offset + 3], static_cast<std::uint64_t>(def->maximum));
    if (number < static_cast<std::uint64_t>(def->minimum) ||
        (parts[offset + 4] != def->firstChoice && parts[offset + 4] != def->secondChoice))
        throw std::runtime_error("Invalid module setting from agent.");
    if (parts[offset + 5].size() > 32) throw std::runtime_error("Invalid keybind state.");
    return {parts[offset], unsignedNumber(parts[offset + 1]), parts[offset + 2] == "1", static_cast<int>(number), parts[offset + 4], parts[offset + 5]};
}
inline std::vector<ModuleState> readModules(Connection& connection) {
    connection.write("MODULES 1");
    auto header = fields(connection.read());
    if (header.size() != 3 || header[0] != "MODULES" || header[1] != "1" || header[2] != "2")
        throw std::runtime_error("Module protocol unavailable. Replace the agent and frontend from the same build.");
    std::vector<ModuleState> result;
    for (int i = 0; i < 2; ++i) {
        auto line = fields(connection.read());
        if (line.size() < 2 || line[0] != "MODULE" || line[1] != "1") throw std::runtime_error("Invalid module snapshot.");
        auto module = parseModule(line, 2);
        if (!result.empty() && result[0].id == module.id) throw std::runtime_error("Duplicate module state from agent.");
        result.push_back(module);
    }
    return result;
}
struct AgentStats { std::uint64_t pings = 0, uptime = 0, logCount = 0; };
struct AgentEvent { std::uint64_t sequence, epoch; std::string code; };
inline AgentStats readStats(Connection& connection) {
    connection.write("STATS 1"); auto line = fields(connection.read());
    if (line.size() != 5 || line[0] != "STATS" || line[1] != "1") throw std::runtime_error("Invalid agent statistics.");
    return {unsignedNumber(line[2]), unsignedNumber(line[3]), unsignedNumber(line[4], 100)};
}
inline std::vector<AgentEvent> readEvents(Connection& connection) {
    connection.write("LOGS 1"); auto header = fields(connection.read());
    if (header.size() != 3 || header[0] != "LOGS" || header[1] != "1") throw std::runtime_error("Invalid event snapshot.");
    auto count = unsignedNumber(header[2], 100);
    std::vector<AgentEvent> result;
    for (std::uint64_t i = 0; i < count; ++i) {
        auto line = fields(connection.read());
        if (line.size() != 5 || line[0] != "EVENT" || line[1] != "1" || line[4].size() > 32 ||
            line[4].find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") != std::string::npos) throw std::runtime_error("Invalid agent event.");
        result.push_back({unsignedNumber(line[2]), unsignedNumber(line[3]), line[4]});
    }
    return result;
}
}
