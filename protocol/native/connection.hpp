#pragma once
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <bcrypt.h>
#include "config.hpp"
#include <array>
#include <chrono>
#include <sstream>

namespace foundation {
class Winsock {
public:
    Winsock() {
        WSADATA data{};
        if (WSAStartup(MAKEWORD(2, 2), &data)) throw std::runtime_error("Windows socket initialization failed.");
    }
    ~Winsock() { WSACleanup(); }
    Winsock(const Winsock&) = delete;
    Winsock& operator=(const Winsock&) = delete;
};
inline std::string encodeHex(const unsigned char* data, size_t size) {
    static constexpr char digits[] = "0123456789abcdef";
    std::string out;
    for (size_t i = 0; i < size; ++i) { out += digits[data[i] >> 4]; out += digits[data[i] & 15]; }
    return out;
}
inline std::string nonce() {
    std::array<unsigned char, 32> bytes{};
    if (BCryptGenRandom(nullptr, bytes.data(), static_cast<ULONG>(bytes.size()), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0)
        throw std::runtime_error("Windows random generator failed.");
    return encodeHex(bytes.data(), bytes.size());
}
inline std::string proof(const std::vector<unsigned char>& key, const std::string& role,
                         const std::string& client, const std::string& server) {
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    BCRYPT_HASH_HANDLE hash = nullptr;
    std::array<unsigned char, 32> result{};
    std::string message = role + "|1|" + client + "|" + server;
    NTSTATUS status = BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, BCRYPT_ALG_HANDLE_HMAC_FLAG);
    if (status >= 0) status = BCryptCreateHash(algorithm, &hash, nullptr, 0,
        const_cast<PUCHAR>(key.data()), static_cast<ULONG>(key.size()), 0);
    if (status >= 0) status = BCryptHashData(hash, reinterpret_cast<PUCHAR>(message.data()), static_cast<ULONG>(message.size()), 0);
    if (status >= 0) status = BCryptFinishHash(hash, result.data(), static_cast<ULONG>(result.size()), 0);
    if (hash) BCryptDestroyHash(hash);
    if (algorithm) BCryptCloseAlgorithmProvider(algorithm, 0);
    if (status < 0) throw std::runtime_error("Windows HMAC-SHA256 failed.");
    return encodeHex(result.data(), result.size());
}
inline bool sameProof(const std::string& actual, const std::string& expected) {
    if (!isHex(actual) || !isHex(expected)) return false;
    volatile unsigned char difference = 0;
    for (size_t i = 0; i < actual.size(); ++i) difference = static_cast<unsigned char>(difference | (actual[i] ^ expected[i]));
    return difference == 0;
}
inline std::vector<std::string> fields(const std::string& line) {
    std::vector<std::string> result;
    size_t pos = 0;
    while (true) {
        auto next = line.find(' ', pos);
        result.push_back(line.substr(pos, next == std::string::npos ? next : next - pos));
        if (next == std::string::npos) return result;
        pos = next + 1;
    }
}
class Connection {
    SOCKET socket_ = INVALID_SOCKET;
public:
    Connection() = default;
    Connection(const Connection&) = delete;
    Connection& operator=(const Connection&) = delete;
    ~Connection() {
        if (socket_ != INVALID_SOCKET) { shutdown(socket_, SD_BOTH); closesocket(socket_); }
    }
    void connect(unsigned short port) {
        socket_ = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (socket_ == INVALID_SOCKET) throw std::runtime_error("Cannot create localhost socket.");
        u_long nonblocking = 1;
        ioctlsocket(socket_, FIONBIO, &nonblocking);
        sockaddr_in address{};
        address.sin_family = AF_INET;
        address.sin_port = htons(port);
        address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        int rc = ::connect(socket_, reinterpret_cast<sockaddr*>(&address), sizeof(address));
        if (rc == SOCKET_ERROR) {
            if (WSAGetLastError() != WSAEWOULDBLOCK) throw std::runtime_error("Connection failed. Start the Fabric client or standalone agent first.");
            fd_set writable, errors;
            FD_ZERO(&writable); FD_ZERO(&errors); FD_SET(socket_, &writable); FD_SET(socket_, &errors);
            timeval timeout{2, 0};
            rc = select(0, nullptr, &writable, &errors, &timeout);
            int error = 0, size = sizeof(error);
            if (rc <= 0 || getsockopt(socket_, SOL_SOCKET, SO_ERROR, reinterpret_cast<char*>(&error), &size) || error || FD_ISSET(socket_, &errors))
                throw std::runtime_error("Agent unavailable at 127.0.0.1. Start it and check the configured port.");
        }
        nonblocking = 0;
        ioctlsocket(socket_, FIONBIO, &nonblocking);
        DWORD timeout = 1500;
        setsockopt(socket_, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<char*>(&timeout), sizeof(timeout));
        setsockopt(socket_, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<char*>(&timeout), sizeof(timeout));
        BOOL noDelay = TRUE;
        setsockopt(socket_, IPPROTO_TCP, TCP_NODELAY, reinterpret_cast<char*>(&noDelay), sizeof(noDelay));
    }
    void write(const std::string& frame) {
        auto line = frame + "\n";
        size_t offset = 0;
        while (offset < line.size()) {
            int sent = send(socket_, line.data() + offset, static_cast<int>(line.size() - offset), 0);
            if (sent <= 0) throw std::runtime_error("Cannot send to agent; the connection closed or timed out.");
            offset += sent;
        }
    }
    std::string read() {
        std::string result;
        auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(3000);
        while (true) {
            auto remaining = std::chrono::duration_cast<std::chrono::microseconds>(deadline - std::chrono::steady_clock::now()).count();
            if (remaining <= 0) throw std::runtime_error("Agent response timed out. Reconnect after checking its log.");
            fd_set readable;
            FD_ZERO(&readable); FD_SET(socket_, &readable);
            timeval wait{static_cast<long>(remaining / 1000000), static_cast<long>(remaining % 1000000)};
            if (select(0, &readable, nullptr, nullptr, &wait) <= 0)
                throw std::runtime_error("Agent response timed out. Reconnect after checking its log.");
            char c;
            int count = recv(socket_, &c, 1, 0);
            if (count <= 0) throw std::runtime_error("Agent disconnected or timed out. Check its log and reconnect.");
            if (c == '\n') break;
            if (c < 32 || c > 126 || result.size() >= 512) throw std::runtime_error("Agent sent an invalid protocol frame.");
            result += c;
        }
        if (result == "ERROR VERSION") throw std::runtime_error("Protocol version mismatch. Rebuild both components together.");
        if (result == "ERROR AUTH") throw std::runtime_error("Authentication rejected. Both components need the same configuration file.");
        if (result.rfind("ERROR ", 0) == 0) throw std::runtime_error("Agent rejected the session (" + result.substr(6) + "). Reconnect or check its log.");
        return result;
    }
    std::string authenticate(const Settings& settings) {
        auto client = nonce();
        write("HELLO 1 " + client);
        auto challenge = fields(read());
        if (challenge.size() != 4 || challenge[0] != "CHALLENGE" || challenge[1] != "1" || !isHex(challenge[2]))
            throw std::runtime_error("Invalid agent hello or protocol version. Rebuild both components.");
        if (!sameProof(challenge[3], proof(settings.token, "server", client, challenge[2])))
            throw std::runtime_error("Agent authentication failed. Check that both components use the same configuration.");
        write("AUTH 1 " + proof(settings.token, "client", client, challenge[2]));
        auto ready = fields(read());
        if (ready.size() != 4 || ready[0] != "READY" || ready[1] != "1" || ready[2] != "1.21.11" ||
            (ready[3] != "FABRIC" && ready[3] != "STANDALONE"))
            throw std::runtime_error("Unsupported agent, game version, or runtime mode.");
        return ready[3];
    }
    void ping() { write("PING 1"); if (read() != "PONG 1") throw std::runtime_error("Invalid heartbeat response."); }
    void verifyIdentity(const std::string& pid, const std::string& instance) {
        write("IDENTITY 1");
        if (read() != "IDENTITY 1 " + pid + " " + instance)
            throw std::runtime_error("Port belongs to a different JVM. Check the selected instance and its configuration.");
    }
    /** Also frees the port, so another game can be injected. Older agents end the session instead of answering. */
    void release() { write("RELEASE 1"); try { read(); } catch (const std::exception&) {} }
    void goodbye() { write("BYE 1"); if (read() != "BYE 1") throw std::runtime_error("Agent did not acknowledge disconnect."); }
};
}
