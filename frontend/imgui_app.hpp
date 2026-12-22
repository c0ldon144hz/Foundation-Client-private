#pragma once
#include "client_state.hpp"
namespace foundation {
int runInterface(HINSTANCE instance, int show, ClientController& client, const std::filesystem::path& java,
                 const std::filesystem::path& mods, const std::filesystem::path& preferences);
}
