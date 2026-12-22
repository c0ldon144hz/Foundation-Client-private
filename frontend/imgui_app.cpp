#include "imgui_app.hpp"
#include "foundation_assets.hpp"
#include "games.hpp"
#include "ui_preferences.hpp"
#include "imgui.h"
#include "imgui_impl_win32.h"
#include "imgui_impl_dx11.h"
#include <d3d11.h>
#include <dwmapi.h>
#include <wincodec.h>
#include <commdlg.h>
#include <algorithm>
#include <cfloat>
#include <cmath>
#include <cstdio>

#ifndef FOUNDATION_START_PAGE
#define FOUNDATION_START_PAGE 0 // Screenshot builds open Settings (1) without a click.
#endif

extern IMGUI_IMPL_API LRESULT ImGui_ImplWin32_WndProcHandler(HWND, UINT, WPARAM, LPARAM);
namespace foundation {
namespace {
// Foundation Client 1.0 design language, shared with the in-game menu (Theme.java). Colors are written 0xAARRGGBB.
struct Look { ImU32 accent, accent2, bg, panel, elevated, enabled, text, sub, border, error; float radius; };
constexpr Look MIDNIGHT{0xffa78bfa, 0xff7c5cfc, 0xff0c0c10, 0xff131318, 0xff1a1a22, 0xff8b5cf6, 0xfff5f5f7, 0xff93939f, 0x14ffffff, 0xffff607d, 9};
/** Accents of games still on a Foundation from before themes: Violet, Pink, Blue, Mint, Amber, Rose. */
constexpr ImU32 LEGACY[6][2]{{0xffa78bfa, 0xff7c5cfc}, {0xffe08cff, 0xffb84de0}, {0xff7fb7ff, 0xff3f86e8},
    {0xff6fe5c1, 0xff2fb890}, {0xffffc070, 0xffe0922e}, {0xffff7a9a, 0xffe0456b}};
constexpr ImU32 GOOD = 0xff7ee2b8, WHITE = 0xffffffff;
constexpr float WIDTH = 380, HEIGHT = 640, MIN_WIDTH = 340, MIN_HEIGHT = 560, BAR = 46, PAD = 18;
struct Graphics {
    ID3D11Device* device = nullptr;
    ID3D11DeviceContext* context = nullptr;
    IDXGISwapChain* swap = nullptr;
    ID3D11RenderTargetView* target = nullptr;
    ID3D11ShaderResourceView *bloom = nullptr, *logo = nullptr;
    HICON icon = nullptr;
    bool closing = false;
    UINT pendingWidth = 0, pendingHeight = 0;
    void create(HWND window) {
        DXGI_SWAP_CHAIN_DESC description{};
        description.BufferCount = 2; description.BufferDesc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        description.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT; description.OutputWindow = window;
        description.SampleDesc.Count = 1; description.Windowed = TRUE; description.SwapEffect = DXGI_SWAP_EFFECT_DISCARD;
        D3D_FEATURE_LEVEL actual; const D3D_FEATURE_LEVEL levels[]{D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_0};
        HRESULT result = D3D11CreateDeviceAndSwapChain(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0, levels, 2,
            D3D11_SDK_VERSION, &description, &swap, &device, &actual, &context);
        if (FAILED(result)) result = D3D11CreateDeviceAndSwapChain(nullptr, D3D_DRIVER_TYPE_WARP, nullptr, 0, levels, 2,
            D3D11_SDK_VERSION, &description, &swap, &device, &actual, &context);
        if (FAILED(result)) throw std::runtime_error("DirectX 11 initialization failed. Check your display driver.");
        target = makeTarget();
    }
    ID3D11RenderTargetView* makeTarget() {
        ID3D11Texture2D* buffer = nullptr; ID3D11RenderTargetView* view = nullptr;
        if (FAILED(swap->GetBuffer(0, IID_PPV_ARGS(&buffer)))) throw std::runtime_error("Cannot obtain render buffer.");
        HRESULT result = device->CreateRenderTargetView(buffer, nullptr, &view); buffer->Release();
        if (FAILED(result)) throw std::runtime_error("Cannot create render target.");
        return view;
    }
    /** After the window was resized: new buffers of the new size. */
    void resize() {
        if (!pendingWidth || !pendingHeight) return;
        if (target) { target->Release(); target = nullptr; }
        swap->ResizeBuffers(0, pendingWidth, pendingHeight, DXGI_FORMAT_UNKNOWN, 0);
        target = makeTarget();
        pendingWidth = pendingHeight = 0;
    }
    /** Decodes a PNG with Windows' own codec. Artwork is decoration, so a failure only leaves it out. */
    ID3D11ShaderResourceView* picture(const unsigned char* bytes, size_t size, bool alsoIcon = false) {
        IWICImagingFactory* factory = nullptr; IWICStream* stream = nullptr; IWICBitmapDecoder* decoder = nullptr;
        IWICBitmapFrameDecode* frame = nullptr; IWICFormatConverter* converter = nullptr; ID3D11ShaderResourceView* view = nullptr;
        UINT width = 0, height = 0; std::vector<unsigned char> pixels;
        if (SUCCEEDED(CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&factory))) &&
            SUCCEEDED(factory->CreateStream(&stream)) && SUCCEEDED(stream->InitializeFromMemory(const_cast<BYTE*>(bytes), static_cast<DWORD>(size))) &&
            SUCCEEDED(factory->CreateDecoderFromStream(stream, nullptr, WICDecodeMetadataCacheOnLoad, &decoder)) &&
            SUCCEEDED(decoder->GetFrame(0, &frame)) && SUCCEEDED(factory->CreateFormatConverter(&converter)) &&
            SUCCEEDED(converter->Initialize(frame, GUID_WICPixelFormat32bppRGBA, WICBitmapDitherTypeNone, nullptr, 0, WICBitmapPaletteTypeCustom)) &&
            SUCCEEDED(converter->GetSize(&width, &height)) && width && height && width <= 2048 && height <= 2048) {
            pixels.resize(static_cast<size_t>(width) * height * 4);
            if (SUCCEEDED(converter->CopyPixels(nullptr, width * 4, static_cast<UINT>(pixels.size()), pixels.data()))) {
                D3D11_TEXTURE2D_DESC texture{}; texture.Width = width; texture.Height = height; texture.MipLevels = texture.ArraySize = 1;
                texture.Format = DXGI_FORMAT_R8G8B8A8_UNORM; texture.SampleDesc.Count = 1; texture.BindFlags = D3D11_BIND_SHADER_RESOURCE;
                D3D11_SUBRESOURCE_DATA data{}; data.pSysMem = pixels.data(); data.SysMemPitch = width * 4; ID3D11Texture2D* image = nullptr;
                if (SUCCEEDED(device->CreateTexture2D(&texture, &data, &image))) { device->CreateShaderResourceView(image, nullptr, &view); image->Release(); }
                if (alsoIcon) {
                    for (size_t i = 0; i < pixels.size(); i += 4) std::swap(pixels[i], pixels[i + 2]);
                    std::vector<unsigned char> mask(static_cast<size_t>(width) * height);
                    icon = CreateIcon(nullptr, static_cast<int>(width), static_cast<int>(height), 1, 32, mask.data(), pixels.data());
                }
            }
        }
        if (converter) converter->Release();
        if (frame) frame->Release();
        if (decoder) decoder->Release();
        if (stream) stream->Release();
        if (factory) factory->Release();
        return view;
    }
    ~Graphics() {
        if (icon) DestroyIcon(icon);
        if (bloom) bloom->Release();
        if (logo) logo->Release();
        if (target) target->Release();
        if (swap) swap->Release();
        if (context) context->Release();
        if (device) device->Release();
    }
};
Graphics* graphics = nullptr;
float uiScale = 1;
/** Where the draggable part of the title bar ends: the window buttons start there. */
float dragLimit = 0;
ImFont *bodyFont = nullptr, *strongFont = nullptr, *smallFont = nullptr, *monoFont = nullptr;
float S(float value) { return std::round(value * uiScale); }
LRESULT CALLBACK windowProc(HWND window, UINT message, WPARAM wParam, LPARAM lParam) {
    switch (message) {
    case WM_NCCALCSIZE: if (wParam) return 0; break; // The whole window is client area; the app paints its own frame.
    case WM_NCHITTEST: {
        POINT point{static_cast<short>(LOWORD(lParam)), static_cast<short>(HIWORD(lParam))}; ScreenToClient(window, &point);
        RECT box{}; GetClientRect(window, &box);
        const LONG edge = static_cast<LONG>(S(6));
        bool left = point.x < edge, right = point.x >= box.right - edge, top = point.y < edge, bottom = point.y >= box.bottom - edge;
        if (top && left) return HTTOPLEFT;
        if (top && right) return HTTOPRIGHT;
        if (bottom && left) return HTBOTTOMLEFT;
        if (bottom && right) return HTBOTTOMRIGHT;
        if (left) return HTLEFT;
        if (right) return HTRIGHT;
        if (top) return HTTOP;
        if (bottom) return HTBOTTOM;
        // The painted title bar drags the window like a normal one, up to its buttons.
        return point.y < static_cast<LONG>(S(BAR)) && point.x < static_cast<LONG>(dragLimit) ? HTCAPTION : HTCLIENT;
    }
    case WM_GETMINMAXINFO: {
        auto info = reinterpret_cast<MINMAXINFO*>(lParam);
        info->ptMinTrackSize = {static_cast<LONG>(S(MIN_WIDTH)), static_cast<LONG>(S(MIN_HEIGHT))};
        return 0;
    }
    case WM_SIZE:
        if (graphics && wParam != SIZE_MINIMIZED) { graphics->pendingWidth = LOWORD(lParam); graphics->pendingHeight = HIWORD(lParam); }
        break;
    default: break;
    }
    if (ImGui::GetCurrentContext() && ImGui_ImplWin32_WndProcHandler(window, message, wParam, lParam)) return 1;
    switch (message) {
    case WM_DPICHANGED: return 0;
    case WM_SYSCOMMAND: if ((wParam & 0xfff0) == SC_KEYMENU && lParam != ' ') return 0; break;
    case WM_CLOSE: if (graphics) graphics->closing = true; return 0;
    case WM_DESTROY: PostQuitMessage(0); return 0;
    default: break;
    }
    return DefWindowProcW(window, message, wParam, lParam);
}
std::string utf8(const std::wstring& value) {
    if (value.empty()) return {};
    int size = WideCharToMultiByte(CP_UTF8, 0, value.c_str(), static_cast<int>(value.size()), nullptr, 0, nullptr, nullptr);
    std::string text(static_cast<size_t>(size), '\0');
    WideCharToMultiByte(CP_UTF8, 0, value.c_str(), static_cast<int>(value.size()), text.data(), size, nullptr, nullptr); return text;
}
std::filesystem::path pathFromUtf8(const char* value) { return std::filesystem::u8path(value); }

/** 0xAARRGGBB to Dear ImGui's packed color, with an extra fade. */
ImU32 col(ImU32 argb, float fade = 1) {
    auto alpha = static_cast<ImU32>(static_cast<float>(argb >> 24) * std::clamp(fade, 0.0f, 1.0f));
    return alpha << IM_COL32_A_SHIFT | ((argb >> 16) & 255) << IM_COL32_R_SHIFT | ((argb >> 8) & 255) << IM_COL32_G_SHIFT | (argb & 255) << IM_COL32_B_SHIFT;
}
ImU32 mix(ImU32 a, ImU32 b, float t) {
    t = std::clamp(t, 0.0f, 1.0f); ImU32 result = 0;
    for (int shift = 0; shift < 32; shift += 8) {
        float from = static_cast<float>((a >> shift) & 255), to = static_cast<float>((b >> shift) & 255);
        result |= static_cast<ImU32>(from + (to - from) * t) << shift;
    }
    return result;
}
float luma(ImU32 c) { return (0.299f * static_cast<float>((c >> 16) & 255) + 0.587f * static_cast<float>((c >> 8) & 255) + 0.114f * static_cast<float>(c & 255)) / 255; }
/** Readable text on a fill of that color. */
ImU32 ink(ImU32 fill) { return luma(fill) > 0.62f ? 0xff0b0b0f : WHITE; }
Look mixLook(const Look& a, const Look& b, float t) {
    return {mix(a.accent, b.accent, t), mix(a.accent2, b.accent2, t), mix(a.bg, b.bg, t), mix(a.panel, b.panel, t), mix(a.elevated, b.elevated, t),
        mix(a.enabled, b.enabled, t), mix(a.text, b.text, t), mix(a.sub, b.sub, t), mix(a.border, b.border, t), mix(a.error, b.error, t),
        a.radius + (b.radius - a.radius) * t};
}
bool sameLook(const Look& a, const Look& b) {
    return a.accent == b.accent && a.accent2 == b.accent2 && a.bg == b.bg && a.panel == b.panel && a.elevated == b.elevated &&
        a.enabled == b.enabled && a.text == b.text && a.sub == b.sub && a.border == b.border && a.error == b.error && a.radius == b.radius;
}
float easeOut(float t) { t = std::clamp(t, 0.0f, 1.0f); float u = 1 - t; return 1 - u * u * u; }
float easeInOutQuint(float t) { t = std::clamp(t, 0.0f, 1.0f); return t < 0.5f ? 16 * t * t * t * t * t : 1 - std::pow(-2 * t + 2, 5.0f) / 2; }
const ModuleState* moduleFor(const ClientSnapshot& state, const std::string& id) {
    for (const auto& module : state.modules) if (module.id == id) return &module;
    return nullptr;
}
/** What to do about it, in plain words. The exact text stays in the activity log. */
std::string plain(const std::string& error) {
    auto is = [&](const char* part) { return error.find(part) != std::string::npos; };
    if (is("INITIALIZATION")) return "Foundation couldn't open its connection. Another game may be using it. Close that game, or restart this one.";
    if (auto live = error.find("LIVE: "); live != std::string::npos) return error.substr(live + 6);
    if (is("JDK not found") || is("not a full JDK") || is("JDK 21 java.exe")) return "Java 21 wasn't found. Choose it in Settings.";
    if (is("STALE_SELECTION") || is("TARGET_MISMATCH") || is("INVALID_PID")) return "That game changed while injecting. Try again.";
    if (is("PERMISSION")) return "Windows blocked it. Run Minecraft and this app the same way, not just one as administrator.";
    if (is("cancelled")) return "Cancelled.";
    if (is("AUTH") || is("uthentication")) return "The game and this app use different connection settings. Restart Minecraft, then try again.";
    if (is("timed out") || is("TIMEOUT")) return "Minecraft didn't answer in time. Try again when it has finished loading.";
    return error;
}
enum class Tone { Neutral, Good, Bad, Busy };
struct View {
    ClientController& client;
    GameScanner& scanner;
    HWND window;
    UiPreferences preferences;
    std::filesystem::path preferencePath, standard;
    char java[32768]{}, mods[4096]{};
    Search search{};
    DWORD selected = 0;
    bool chosen = false;
    int page = FOUNDATION_START_PAGE;
    int draft[2]{}; std::uint64_t draftRevision[2]{UINT64_MAX, UINT64_MAX};
    std::map<ImGuiID, float> glide{};
    Look look = MIDNIGHT, from = MIDNIGHT, to = MIDNIGHT;
    double lookAt = -10;
    // Feedback: a toast that slides in when something worth knowing happens.
    std::string toast{}; Tone toastTone = Tone::Neutral; double toastAt = -10;
    bool wasConnected = false; std::string lastError{};

    ImDrawList* list() { return ImGui::GetWindowDrawList(); }
    float W() const { return ImGui::GetIO().DisplaySize.x; }
    float H() const { return ImGui::GetIO().DisplaySize.y; }
    double now() const { return ImGui::GetTime(); }
    float toward(ImGuiID id, float target, float rate = 16) {
        auto& value = glide.emplace(id, target).first->second;
        value += (target - value) * (1 - std::exp(-rate * std::min(0.1f, ImGui::GetIO().DeltaTime)));
        return value;
    }
    void write(ImFont* font, float x, float y, ImU32 color, const std::string& text) { list()->AddText(font, font->FontSize, {std::round(x), std::round(y)}, col(color), text.c_str()); }
    float wide(ImFont* font, const std::string& text) { return font->CalcTextSizeA(font->FontSize, FLT_MAX, 0, text.c_str()).x; }
    float tall(ImFont* font, const std::string& text, float wrap) { return font->CalcTextSizeA(font->FontSize, FLT_MAX, wrap, text.c_str()).y; }
    void wrapped(ImFont* font, ImU32 color, const std::string& text) {
        ImGui::PushFont(font); ImGui::PushStyleColor(ImGuiCol_Text, col(color)); ImGui::TextWrapped("%s", text.c_str()); ImGui::PopStyleColor(); ImGui::PopFont();
    }
    /** An invisible button that eases a hover value for it, with a focus ring for the keyboard. */
    bool press(const char* id, ImVec2 size, float& hover, float* held = nullptr) {
        bool clicked = ImGui::InvisibleButton(id, size); bool over = ImGui::IsItemHovered();
        if (over) ImGui::SetMouseCursor(ImGuiMouseCursor_Hand);
        hover = toward(ImGui::GetItemID(), over ? 1.0f : 0.0f, 22);
        if (held) *held = toward(ImGui::GetItemID() + 7, ImGui::IsItemActive() ? 1.0f : 0.0f, 30);
        if (ImGui::IsItemFocused() && ImGui::GetIO().NavVisible)
            list()->AddRect(ImGui::GetItemRectMin(), ImGui::GetItemRectMax(), col(look.accent), S(9), 0, S(2));
        return clicked;
    }
    void shadow(ImVec2 a, ImVec2 b, float round, float strength) {
        for (int i = 3; i > 0; --i) {
            float grow = S(static_cast<float>(i) * 2);
            list()->AddRectFilled({a.x - grow * 0.5f, a.y + grow * 0.4f}, {b.x + grow * 0.5f, b.y + grow}, col(0xff000000, strength * 0.09f), round + grow);
        }
    }
    void spinner(ImVec2 c, float r, ImU32 color) {
        float start = static_cast<float>(now() * 5.5);
        list()->PathArcTo(c, r, start, start + 4.2f, 24);
        list()->PathStroke(col(color), 0, S(2));
    }
    // ------------------------------------------------------------------ icons, drawn as lines
    void iconCube(ImVec2 c, float s, ImU32 color) {
        ImVec2 top{c.x, c.y - s}, upperRight{c.x + s * 0.87f, c.y - s * 0.5f}, lowerRight{c.x + s * 0.87f, c.y + s * 0.5f}, bottom{c.x, c.y + s},
            lowerLeft{c.x - s * 0.87f, c.y + s * 0.5f}, upperLeft{c.x - s * 0.87f, c.y - s * 0.5f};
        ImVec2 hex[]{top, upperRight, lowerRight, bottom, lowerLeft, upperLeft};
        list()->AddPolyline(hex, 6, col(color), ImDrawFlags_Closed, S(1.6f));
        list()->AddLine(c, upperLeft, col(color), S(1.6f)); list()->AddLine(c, upperRight, col(color), S(1.6f)); list()->AddLine(c, bottom, col(color), S(1.6f));
    }
    void iconCheck(ImVec2 c, float s, ImU32 color) {
        ImVec2 pts[]{{c.x - s * 0.55f, c.y}, {c.x - s * 0.15f, c.y + s * 0.4f}, {c.x + s * 0.6f, c.y - s * 0.45f}};
        list()->AddPolyline(pts, 3, col(color), 0, S(2));
    }
    void iconCross(ImVec2 c, float s, ImU32 color) {
        list()->AddLine({c.x - s, c.y - s}, {c.x + s, c.y + s}, col(color), S(1.8f)); list()->AddLine({c.x + s, c.y - s}, {c.x - s, c.y + s}, col(color), S(1.8f));
    }
    void iconInfo(ImVec2 c, float s, ImU32 color) {
        list()->AddCircle(c, s, col(color), 24, S(1.6f));
        list()->AddLine({c.x, c.y - s * 0.1f}, {c.x, c.y + s * 0.5f}, col(color), S(1.8f)); list()->AddCircleFilled({c.x, c.y - s * 0.45f}, S(1.3f), col(color));
    }
    void iconHome(ImVec2 c, float s, ImU32 color) {
        ImVec2 roof[]{{c.x - s, c.y - s * 0.1f}, {c.x, c.y - s}, {c.x + s, c.y - s * 0.1f}};
        list()->AddPolyline(roof, 3, col(color), 0, S(1.6f));
        ImVec2 body[]{{c.x - s * 0.7f, c.y - s * 0.35f}, {c.x - s * 0.7f, c.y + s * 0.85f}, {c.x + s * 0.7f, c.y + s * 0.85f}, {c.x + s * 0.7f, c.y - s * 0.35f}};
        list()->AddPolyline(body, 4, col(color), 0, S(1.6f));
    }
    void iconSliders(ImVec2 c, float s, ImU32 color) {
        for (int i = -1; i <= 1; ++i) {
            float y = c.y + s * 0.6f * static_cast<float>(i), knob = c.x + s * 0.45f * static_cast<float>(i == 0 ? -1 : 1);
            list()->AddLine({c.x - s, y}, {c.x + s, y}, col(color), S(1.5f)); list()->AddCircleFilled({knob, y}, S(2.4f), col(color));
        }
    }
    // ------------------------------------------------------------------ buttons and switches
    /** Secondary pill button. */
    bool pill(const char* label, ImVec2 size, bool enabled, ImFont* font) {
        auto at = ImGui::GetCursorScreenPos(); float hover = 0, held = 0;
        ImGui::BeginDisabled(!enabled); bool clicked = press(label, size, hover, &held); ImGui::EndDisabled();
        if (!enabled) hover = held = 0;
        float shrink = S(1.5f) * held;
        ImVec2 a{at.x + shrink, at.y + shrink}, b{at.x + size.x - shrink, at.y + size.y - shrink}; float round = (b.y - a.y) / 2;
        list()->AddRectFilled(a, b, col(mix(look.elevated, mix(look.elevated, WHITE, 0.08f), hover), enabled ? 1 : 0.55f), round);
        list()->AddRect(a, b, col(mix(look.border, 0x30ffffff, hover)), round);
        std::string text = label; text = text.substr(0, text.find("##"));
        write(font, at.x + (size.x - wide(font, text)) / 2, at.y + (size.y - font->FontSize) / 2, enabled ? look.text : mix(look.sub, look.bg, 0.4f), text);
        return clicked && enabled;
    }
    /** The main action: an accent gradient that glows, presses in, and spins while it works. */
    bool primary(const char* label, ImVec2 size, bool enabled, bool working, bool done = false) {
        auto at = ImGui::GetCursorScreenPos(); float hover = 0, held = 0;
        ImGui::BeginDisabled(!enabled); bool clicked = press(label, size, hover, &held); ImGui::EndDisabled();
        if (!enabled) hover = held = 0;
        float shrink = S(2) * held, round = (size.y - 2 * shrink) / 2;
        ImVec2 a{at.x + shrink, at.y + shrink}, b{at.x + size.x - shrink, at.y + size.y - shrink};
        ImU32 left = enabled ? mix(look.accent, WHITE, 0.1f * hover) : mix(look.elevated, look.accent, 0.25f);
        ImU32 right = enabled ? mix(look.accent2, WHITE, 0.08f * hover) : mix(look.elevated, look.accent2, 0.2f);
        if (enabled) for (int i = 4; i > 0; --i) {
            float grow = S(static_cast<float>(i) * 2.5f);
            list()->AddRectFilled({a.x - grow, a.y - grow + S(2)}, {b.x + grow, b.y + grow + S(2)}, col(look.accent, 0.035f + 0.03f * hover), round + grow);
        }
        list()->AddCircleFilled({a.x + round, a.y + round}, round, col(left), 32);
        list()->AddCircleFilled({b.x - round, a.y + round}, round, col(right), 32);
        list()->AddRectFilledMultiColor({a.x + round, a.y}, {b.x - round, b.y}, col(left), col(right), col(right), col(left));
        list()->AddLine({a.x + round, a.y + S(1)}, {b.x - round, a.y + S(1)}, col(WHITE, 0.18f), S(1));
        std::string text = label; text = text.substr(0, text.find("##"));
        ImU32 textColor = enabled ? ink(mix(left, right, 0.5f)) : look.sub;
        float tw = wide(strongFont, text), extra = (working || done) ? S(20) : 0, x = at.x + (size.x - tw - extra) / 2 + extra, y = at.y + (size.y - strongFont->FontSize) / 2;
        if (working) spinner({x - S(12), at.y + size.y / 2}, S(6), textColor);
        else if (done) iconCheck({x - S(12), at.y + size.y / 2}, S(6), textColor);
        write(strongFont, x, y, textColor, text);
        return clicked && enabled;
    }
    /** An on/off switch with its name on the left. */
    bool toggle(const char* label, bool on, bool enabled) {
        float width = ImGui::GetContentRegionAvail().x, height = S(28), hover = 0; auto at = ImGui::GetCursorScreenPos();
        ImGui::BeginDisabled(!enabled); bool clicked = press(label, {width, height}, hover); ImGui::EndDisabled();
        float state = toward(ImGui::GetItemID() + 1, on ? 1.0f : 0.0f, 18), w = S(34), h = S(18), x = at.x + width - w, y = at.y + (height - h) / 2;
        write(strongFont, at.x, at.y + (height - strongFont->FontSize) / 2, enabled ? look.text : look.sub, label);
        list()->AddRectFilled({x, y}, {x + w, y + h}, col(mix(mix(look.elevated, mix(look.elevated, WHITE, 0.08f), hover), look.enabled, state), enabled ? 1 : 0.5f), h / 2);
        list()->AddRect({x, y}, {x + w, y + h}, col(mix(look.border, 0x40ffffff, state)), h / 2);
        ImU32 knob = mix(look.sub, luma(look.enabled) > 0.7f ? look.bg : WHITE, state);
        list()->AddCircleFilled({x + h / 2 + (w - h) * state, y + h / 2 + S(1)}, h / 2 - S(3), col(0xff000000, 0.25f));
        list()->AddCircleFilled({x + h / 2 + (w - h) * state, y + h / 2}, h / 2 - S(3), col(knob));
        return clicked && enabled;
    }
    // ------------------------------------------------------------------ frame
    void backdrop() {
        auto draw = list(); ImVec2 size = ImGui::GetIO().DisplaySize;
        draw->AddRectFilledMultiColor({0, 0}, size, col(look.bg), col(look.bg), col(mix(look.bg, look.accent2, 0.07f)), col(mix(look.bg, look.accent2, 0.07f)));
        if (graphics->bloom) {
            double time = now(); float big = std::max(size.x, size.y) * 1.02f;
            float dx = static_cast<float>(std::sin(time * 0.21)) * big * 0.03f, dy = static_cast<float>(std::cos(time * 0.17)) * big * 0.02f;
            auto image = reinterpret_cast<ImTextureID>(graphics->bloom);
            ImVec2 a{size.x - big * 0.5f + dx, -big * 0.62f + dy}, b{-big * 0.62f - dx, size.y - big * 0.36f - dy};
            draw->AddImage(image, a, {a.x + big, a.y + big}, {0, 0}, {1, 1}, col(mix(look.accent, WHITE, 0.35f), 0.85f));
            draw->AddImage(image, b, {b.x + big, b.y + big}, {0, 0}, {1, 1}, col(look.accent2, 0.4f));
        }
        // A hairline frame, since the window has no system border.
        draw->AddRect({0.5f, 0.5f}, {size.x - 0.5f, size.y - 0.5f}, col(look.border), 0, 0, 1);
    }
    /** Connection state for the chip in the title bar and the steps on Home. */
    Tone toneOf(const ClientSnapshot& state, std::string& label) {
        auto view = find(selected); bool mine = view && state.pid == std::to_string(view->game.pid);
        if (mine && state.connected) { label = "Connected"; return Tone::Good; }
        if (mine && state.busy) { label = "Connecting"; return Tone::Busy; }
        if (mine && !state.error.empty()) { label = "Needs attention"; return Tone::Bad; }
        if (view && view->phase == Phase::Ready) { label = "Ready"; return Tone::Neutral; }
        label = search.games.empty() ? "Searching" : "Waiting"; return Tone::Neutral;
    }
    ImU32 toneColor(Tone tone) { return tone == Tone::Good ? GOOD : tone == Tone::Bad ? look.error : tone == Tone::Busy ? look.accent : look.sub; }
    void bar(const ClientSnapshot& state) {
        float w = W();
        if (graphics->logo) list()->AddImageRounded(reinterpret_cast<ImTextureID>(graphics->logo), {S(PAD), S(13)}, {S(PAD + 20), S(33)}, {0, 0}, {1, 1}, IM_COL32_WHITE, S(5));
        write(strongFont, S(PAD + 29), S(23) - strongFont->FontSize / 2, look.text, "Foundation Client");
        float vx = S(PAD + 35) + wide(strongFont, "Foundation Client");
        list()->AddRectFilled({vx, S(15)}, {vx + S(30), S(31)}, col(look.accent, 0.16f), S(8));
        write(monoFont, vx + (S(30) - wide(monoFont, "1.0")) / 2, S(23) - monoFont->FontSize / 2, mix(look.accent, WHITE, 0.3f), "1.0");
        auto button = [&](const char* id, float right, auto draw) {
            ImGui::SetCursorScreenPos({w - S(right), S(9)}); auto at = ImGui::GetCursorScreenPos(); float hover = 0;
            bool clicked = press(id, {S(30), S(28)}, hover);
            list()->AddRectFilled(at, {at.x + S(30), at.y + S(28)}, col(std::string(id) == "close" ? look.error : WHITE, (std::string(id) == "close" ? 0.85f : 0.08f) * hover), S(8));
            draw(ImVec2(at.x + S(15), at.y + S(14)), col(mix(look.sub, WHITE, hover))); return clicked;
        };
        if (button("minimize", PAD + 62, [&](ImVec2 c, ImU32 tint) { list()->AddLine({c.x - S(5), c.y}, {c.x + S(5), c.y}, tint, S(1.5f)); })) ShowWindow(window, SW_MINIMIZE);
        if (button("close", PAD + 30, [&](ImVec2 c, ImU32 tint) {
            list()->AddLine({c.x - S(5), c.y - S(5)}, {c.x + S(5), c.y + S(5)}, tint, S(1.5f)); list()->AddLine({c.x + S(5), c.y - S(5)}, {c.x - S(5), c.y + S(5)}, tint, S(1.5f));
        })) graphics->closing = true;
        // Status chip: a breathing dot, a ring that ripples while connected, a spinner while working.
        std::string label; Tone tone = toneOf(state, label); ImU32 tint = toneColor(tone);
        float cw = wide(smallFont, label) + S(28), cx = w - S(PAD + 70) - cw, cy = S(14), ch = S(20);
        dragLimit = w - S(PAD + 64);
        if (cx > vx + S(40)) {
            float shown = toward(ImGui::GetID("chipwidth"), cw, 12);
            cx = w - S(PAD + 70) - shown;
            list()->AddRectFilled({cx, cy}, {cx + shown, cy + ch}, col(look.elevated, 0.9f), ch / 2);
            list()->AddRect({cx, cy}, {cx + shown, cy + ch}, col(mix(look.border, tint, 0.35f)), ch / 2);
            ImVec2 dot{cx + S(11), cy + ch / 2};
            if (tone == Tone::Busy) spinner(dot, S(4), tint);
            else {
                float pulse = 0.5f + 0.5f * static_cast<float>(std::sin(now() * 2.6));
                if (tone == Tone::Good) { float t = static_cast<float>(std::fmod(now() * 0.8, 1.0)); list()->AddCircle(dot, S(3) + S(6) * t, col(tint, 0.6f * (1 - t)), 20, S(1.2f)); }
                list()->AddCircleFilled(dot, S(3), col(tint, tone == Tone::Neutral ? 0.45f + 0.55f * pulse : 1.0f));
            }
            write(smallFont, cx + S(19), cy + (ch - smallFont->FontSize) / 2, look.text, label);
        }
    }
    /** Home and Settings, with a highlight that slides between them. */
    void nav() {
        float x = S(PAD), y = S(BAR + 4), w = W() - 2 * S(PAD), h = S(30), half = w / 2;
        list()->AddRectFilled({x, y}, {x + w, y + h}, col(look.panel, 0.85f), h / 2);
        list()->AddRect({x, y}, {x + w, y + h}, col(look.border), h / 2);
        float slide = toward(ImGui::GetID("navslide"), static_cast<float>(page), 14);
        ImVec2 a{x + S(3) + half * slide, y + S(3)}, b{a.x + half - S(6), y + h - S(3)};
        list()->AddRectFilled(a, b, col(look.accent, 0.2f), (h - S(6)) / 2);
        list()->AddRect(a, b, col(look.accent, 0.35f), (h - S(6)) / 2);
        const char* names[]{"Home", "Settings"};
        for (int i = 0; i < 2; ++i) {
            ImGui::SetCursorScreenPos({x + half * static_cast<float>(i), y}); float hover = 0;
            ImGui::PushID(i);
            if (press("tab", {half, h}, hover)) { if (page == 1 && i == 0) apply(); page = i; }
            ImGui::PopID();
            ImU32 tint = mix(look.sub, look.text, std::max(hover, page == i ? 1.0f : 0.0f));
            float tw = wide(strongFont, names[i]) + S(20), tx = x + half * static_cast<float>(i) + (half - tw) / 2;
            if (i == 0) iconHome({tx + S(6), y + h / 2}, S(5.5f), tint); else iconSliders({tx + S(6), y + h / 2}, S(5.5f), tint);
            write(strongFont, tx + S(20), y + (h - strongFont->FontSize) / 2, tint, names[i]);
        }
    }
    void toastFrame() {
        float t = static_cast<float>(now() - toastAt);
        if (toast.empty() || t > 4.2f) return;
        float in = easeOut(t / 0.25f), out = t > 3.8f ? easeOut((t - 3.8f) / 0.2f) : 0, show = in * (1 - out);
        float w = W() - 2 * S(PAD), x = S(PAD), y = S(BAR + 40) + S(8) * (show - 1);
        float textW = w - S(48), h = std::max(S(40), tall(smallFont, toast, textW) + S(20));
        ImU32 tint = toastTone == Tone::Good ? GOOD : toastTone == Tone::Bad ? look.error : look.accent;
        auto draw = ImGui::GetForegroundDrawList();
        for (int i = 3; i > 0; --i) { float g = S(static_cast<float>(i) * 2); draw->AddRectFilled({x - g / 2, y + g / 2}, {x + w + g / 2, y + h + g}, col(0xff000000, 0.12f * show), S(10) + g); }
        draw->AddRectFilled({x, y}, {x + w, y + h}, col(mix(look.elevated, tint, 0.08f), 0.97f * show), S(10));
        draw->AddRect({x, y}, {x + w, y + h}, col(tint, 0.55f * show), S(10), 0, S(1.2f));
        draw->AddRectFilled({x + S(6), y + S(8)}, {x + S(8), y + h - S(8)}, col(tint, show), S(1));
        ImVec2 c{x + S(24), y + h / 2};
        draw->AddCircleFilled(c, S(9), col(tint, 0.18f * show));
        if (toastTone == Tone::Good) { ImVec2 pts[]{{c.x - S(4), c.y}, {c.x - S(1), c.y + S(3)}, {c.x + S(4.5f), c.y - S(3.5f)}}; draw->AddPolyline(pts, 3, col(tint, show), 0, S(1.8f)); }
        else if (toastTone == Tone::Bad) { draw->AddLine({c.x - S(3), c.y - S(3)}, {c.x + S(3), c.y + S(3)}, col(tint, show), S(1.8f)); draw->AddLine({c.x + S(3), c.y - S(3)}, {c.x - S(3), c.y + S(3)}, col(tint, show), S(1.8f)); }
        else { draw->AddLine({c.x, c.y - S(1)}, {c.x, c.y + S(4)}, col(tint, show), S(1.8f)); draw->AddCircleFilled({c.x, c.y - S(4)}, S(1.2f), col(tint, show)); }
        draw->AddText(smallFont, smallFont->FontSize, {x + S(40), y + (h - tall(smallFont, toast, textW)) / 2}, col(look.text, show), toast.c_str(), nullptr, textW);
        // A thin bar runs out while it shows.
        float left = 1 - std::clamp((t - 0.25f) / 3.55f, 0.0f, 1.0f);
        draw->AddRectFilled({x + S(12), y + h - S(3)}, {x + S(12) + (w - S(24)) * left, y + h - S(2)}, col(tint, 0.6f * show));
    }
    void feedback(const ClientSnapshot& state) {
        auto view = find(selected); bool mine = view && state.pid == std::to_string(view->game.pid);
        if (mine && state.connected && !wasConnected) { toast = "Connected. Foundation is ready in Minecraft."; toastTone = Tone::Good; toastAt = now(); }
        else if (!state.connected && wasConnected && state.error.empty()) { toast = "Disconnected from Minecraft."; toastTone = Tone::Neutral; toastAt = now(); }
        if (mine && !state.error.empty() && state.error != lastError) { toast = plain(state.error); toastTone = Tone::Bad; toastAt = now(); }
        wasConnected = state.connected; lastError = state.error;
    }
    // ------------------------------------------------------------------ games
    const GameView* find(DWORD pid) const {
        for (const auto& game : search.games) if (game.game.pid == pid) return &game;
        return nullptr;
    }
    static Look lookOf(const GamePalette& p) {
        return {p.accent, p.accent2, p.background, p.panel, p.elevated, p.enabled, p.text, p.subtext, p.border, p.error, static_cast<float>(p.radius)};
    }
    void follow() {
        search = scanner.snapshot();
        if (!chosen || !find(selected)) {
            // Show the most useful game until one is clicked. Nothing is injected by this.
            chosen = false; const GameView* best = nullptr;
            for (const auto& game : search.games) if (!best || game.phase > best->phase) best = &game;
            selected = best ? best->game.pid : 0;
        }
        // Colors follow the theme picked in that game's menu, and fade over when it changes.
        auto current = find(selected); Look want = MIDNIGHT;
        if (current && current->palette.set) want = lookOf(current->palette);
        else if (current && !current->game.folder.empty()) { want.accent = LEGACY[current->accent][0]; want.accent2 = LEGACY[current->accent][1]; }
        else if (search.palette.set) want = lookOf(search.palette);
        else { want.accent = LEGACY[search.accent][0]; want.accent2 = LEGACY[search.accent][1]; }
        if (!sameLook(want, to)) { from = look; to = want; lookAt = now(); }
        look = mixLook(from, to, easeInOutQuint(static_cast<float>((now() - lookAt) / 0.35)));
    }
    void card(const GameView& view, const ClientSnapshot& state, float width) {
        const auto& game = view.game; bool here = game.pid == selected, live = state.connected && state.pid == std::to_string(game.pid);
        const char* tag = live ? "Connected" : view.phase == Phase::Ready ? "Ready" : view.phase == Phase::Starting ? "Starting" : "Not supported";
        ImU32 tint = live ? GOOD : view.phase == Phase::Ready ? look.enabled : view.phase == Phase::Starting ? look.sub : mix(look.sub, look.bg, 0.3f);
        float inner = width - S(76);
        // Profiles in their own folder show its name, so two games are easy to tell apart.
        auto profile = game.folder.filename().wstring();
        std::string where = game.launcher + (profile.empty() || profile == L".minecraft" ? "" : "  \xC2\xB7  " + utf8(profile)), full = where, place = game.place.empty() ? "" : "  \xC2\xB7  " + game.place;
        while (wide(smallFont, full = where + place) > inner && where.size() > 12) {
            if (where.size() > 3 && where.compare(where.size() - 3, 3, "...") == 0) where.resize(where.size() - 3);
            do where.pop_back(); while (!where.empty() && (static_cast<unsigned char>(where.back()) & 0xC0) == 0x80);
            where += "...";
        }
        std::string reason = view.phase == Phase::Unsupported ? view.reason : "";
        float height = S(62) + (reason.empty() ? 0 : tall(smallFont, reason, width - S(28)) + S(6)), hover = 0;
        ImGui::PushID(static_cast<int>(game.pid)); auto at = ImGui::GetCursorScreenPos();
        if (press("game", {width, height}, hover)) { selected = game.pid; chosen = true; }
        float pick = toward(ImGui::GetID("pick"), here ? 1.0f : 0.0f, 14);
        ImGui::PopID();
        float lift = S(1.5f) * hover; at.y -= lift;
        ImVec2 end{at.x + width, at.y + height}; auto draw = list(); float round = S(std::max(6.0f, look.radius + 3));
        shadow(at, end, round, 0.6f + 0.4f * hover);
        draw->AddRectFilled(at, end, col(mix(mix(look.panel, look.elevated, hover * 0.8f), look.accent, 0.07f * pick), 0.96f), round);
        if (pick > 0.01f) for (int i = 2; i > 0; --i) {
            float grow = S(static_cast<float>(i) * 2);
            draw->AddRect({at.x - grow, at.y - grow}, {end.x + grow, end.y + grow}, col(look.accent, 0.08f * pick), round + grow, 0, S(2));
        }
        draw->AddRect(at, end, col(mix(look.border, look.accent, pick)), round, 0, pick > 0.5f ? S(1.5f) : 1.0f);
        // Icon tile with a cube.
        ImVec2 tile{at.x + S(12), at.y + S(14)};
        draw->AddRectFilled(tile, {tile.x + S(36), tile.y + S(36)}, col(look.accent, 0.12f + 0.06f * pick), S(10));
        draw->AddRect(tile, {tile.x + S(36), tile.y + S(36)}, col(look.accent, 0.25f), S(10));
        iconCube({tile.x + S(18), tile.y + S(18)}, S(9), mix(look.accent, WHITE, 0.2f));
        write(strongFont, at.x + S(60), at.y + S(14), view.phase == Phase::Unsupported ? look.sub : look.text, game.version.empty() ? "Minecraft" : "Minecraft " + game.version);
        write(smallFont, at.x + S(60), at.y + S(36), look.sub, full);
        float w = wide(smallFont, tag) + S(26), x = end.x - w - S(10), y = at.y + S(12), h = S(20);
        draw->AddRectFilled({x, y}, {x + w, y + h}, col(tint, 0.13f), h / 2); draw->AddRect({x, y}, {x + w, y + h}, col(tint, 0.3f), h / 2);
        if (view.phase == Phase::Starting) spinner({x + S(11), y + h / 2}, S(3.5f), tint);
        else draw->AddCircleFilled({x + S(11), y + h / 2}, S(3), col(tint));
        write(smallFont, x + S(18), y + (h - smallFont->FontSize) / 2, mix(tint, look.text, 0.3f), tag);
        if (!reason.empty()) draw->AddText(smallFont, smallFont->FontSize, {at.x + S(14), at.y + S(60)}, col(mix(look.sub, look.bg, 0.25f)), reason.c_str(), nullptr, width - S(28));
    }
    void empty(float width) {
        auto at = ImGui::GetCursorScreenPos(); float cx = at.x + width / 2, cy = at.y + S(70);
        double time = now();
        for (int i = 0; i < 3; ++i) {
            float t = static_cast<float>(std::fmod(time * 0.35 + i / 3.0, 1.0));
            list()->AddCircle({cx, cy}, S(18) + S(44) * t, col(look.accent, 0.5f * (1 - t)), 64, S(1.5f));
        }
        float spin = static_cast<float>(time * 1.4);
        list()->AddCircle({cx, cy}, S(16), col(look.border), 48, S(2));
        list()->PathArcTo({cx, cy}, S(16), spin, spin + 1.6f, 20); list()->PathStroke(col(look.accent), 0, S(2.5f));
        iconCube({cx, cy}, S(7), look.text);
        auto middle = [&](ImFont* font, float y, ImU32 color, const char* text) { write(font, cx - wide(font, text) / 2, at.y + y, color, text); };
        middle(strongFont, S(108), look.text, "Looking for Minecraft");
        middle(smallFont, S(130), look.sub, "Start a Fabric 1.21.11 game and it shows up here.");
        ImGui::Dummy({width, S(150)});
    }
    void steps(int done, bool working) {
        const char* names[]{"Found", "Connecting", "Ready"}; auto at = ImGui::GetCursorScreenPos();
        float width = W() - 2 * S(PAD), left = at.x + S(26), gap = (width - S(52)) / 2, y = at.y + S(8);
        float progress = toward(ImGui::GetID("steps"), static_cast<float>(std::max(0, done - 1)), 6);
        list()->AddRectFilled({left, y - S(1)}, {left + gap * 2, y + S(1)}, col(look.border, 2.0f));
        if (progress > 0) list()->AddRectFilledMultiColor({left, y - S(1)}, {left + gap * progress, y + S(1)}, col(look.accent2), col(look.accent), col(look.accent), col(look.accent2));
        for (int i = 0; i < 3; ++i) {
            bool on = i < done, now = working && i == done - 1; float x = left + gap * static_cast<float>(i);
            float lit = toward(ImGui::GetID(names[i]), on ? 1.0f : 0.0f, 10);
            if (now) list()->AddCircleFilled({x, y}, S(9), col(look.accent, 0.2f + 0.15f * static_cast<float>(std::sin(ImGui::GetTime() * 6))));
            list()->AddCircleFilled({x, y}, S(6), col(mix(look.elevated, look.accent, lit)));
            list()->AddCircle({x, y}, S(6), col(mix(look.border, WHITE, lit * 0.3f)), 20, 1);
            if (lit > 0.5f && !now) iconCheck({x, y}, S(3.2f), ink(look.accent));
            write(smallFont, x - wide(smallFont, names[i]) / 2, y + S(12), on ? look.text : look.sub, names[i]);
        }
    }
    void message(const std::string& text, Tone tone, float height) {
        auto at = ImGui::GetCursorScreenPos(); float width = W() - 2 * S(PAD);
        ImU32 tint = tone == Tone::Bad ? look.error : tone == Tone::Good ? GOOD : tone == Tone::Busy ? look.accent : look.sub;
        list()->AddRectFilled(at, {at.x + width, at.y + height}, col(mix(look.panel, tint, 0.05f), 0.9f), S(10));
        list()->AddRect(at, {at.x + width, at.y + height}, col(mix(look.border, tint, tone == Tone::Neutral ? 0.0f : 0.45f)), S(10));
        ImVec2 c{at.x + S(20), at.y + height / 2};
        list()->AddCircleFilled(c, S(10), col(tint, 0.14f));
        if (tone == Tone::Bad) iconCross(c, S(3.5f), tint);
        else if (tone == Tone::Good) iconCheck(c, S(5), tint);
        else if (tone == Tone::Busy) spinner(c, S(5), tint);
        else iconInfo(c, S(6), tint);
        float room = width - S(46), y = at.y + (height - tall(bodyFont, text, room)) / 2;
        list()->PushClipRect(at, {at.x + width, at.y + height}, true);
        list()->AddText(bodyFont, bodyFont->FontSize, {at.x + S(38), std::max(at.y + S(6), y)}, col(tone == Tone::Bad ? mix(look.error, look.text, 0.35f) : look.text), text.c_str(), nullptr, room);
        list()->PopClipRect();
        ImGui::Dummy({width, height});
    }
    void home(const ClientSnapshot& state) {
        float w = W(), h = H(), contentW = w - 2 * S(PAD);
        float top = S(BAR + 44), bottomBlock = S(40 + 10 + 64 + 12 + 46 + 30 + 26);
        ImGui::SetCursorScreenPos({S(PAD), top}); auto at = ImGui::GetCursorScreenPos();
        std::string label = search.games.empty() ? "INSTANCES" : search.games.size() == 1 ? "1 INSTANCE RUNNING" : std::to_string(search.games.size()) + " INSTANCES RUNNING";
        write(monoFont, at.x, at.y, look.sub, label);
        float pulse = 0.5f + 0.5f * static_cast<float>(std::sin(now() * 2.4));
        list()->AddCircleFilled({w - S(PAD) - S(4), at.y + monoFont->FontSize / 2}, S(3), col(look.accent, 0.35f + 0.65f * pulse));
        float listTop = top + S(20), listHeight = std::max(S(110), h - listTop - bottomBlock);
        ImGui::SetCursorScreenPos({S(PAD) - S(4), listTop});
        ImGui::BeginChild("games", {contentW + S(8), listHeight}, ImGuiChildFlags_None, ImGuiWindowFlags_NoBackground);
        ImGui::PushStyleVar(ImGuiStyleVar_ItemSpacing, ImVec2(0, S(10))); ImGui::SetCursorPos({S(4), S(4)}); ImGui::BeginGroup();
        if (search.games.empty()) empty(contentW);
        else for (const auto& game : search.games) card(game, state, contentW);
        ImGui::EndGroup(); ImGui::PopStyleVar(); ImGui::EndChild();

        auto view = find(selected); bool mine = view && state.pid == std::to_string(view->game.pid), live = mine && state.connected, busy = mine && state.busy && !live;
        const auto& files = view ? view->install : search.fallback;
        float y = listTop + listHeight + S(10);
        ImGui::SetCursorScreenPos({S(PAD), y});
        steps(live ? 3 : busy ? 2 : view && view->phase == Phase::Ready ? 1 : 0, busy);
        // One message at a time, the most important one first.
        std::string text; Tone tone = Tone::Neutral;
        if (busy) { text = "Connecting to the Fabric component..."; tone = Tone::Busy; }
        else if (live) { text = state.detail.empty() ? "Connected." : state.detail; tone = Tone::Good; }
        else if (mine && !state.error.empty()) { text = plain(state.error); tone = Tone::Bad; }
        else if (view && view->phase == Phase::Ready) text = "Join a world, then click Activate to open Foundation.";
        else if (view) text = view->phase == Phase::Unsupported ? "Pick another game, or start a Fabric 1.21.11 one." : view->reason;
        else text = "Start Minecraft with a Fabric 1.21.11 profile and join a world.";
        ImGui::SetCursorScreenPos({S(PAD), y + S(48)});
        message(text, tone, S(64));

        ImGui::SetCursorScreenPos({S(PAD), y + S(124)}); ImVec2 size{contentW, S(46)};
        if (busy) { if (pill("Cancel", size, true, strongFont)) client.disconnect(); }
        else if (live) {
            auto origin = ImGui::GetCursorScreenPos(); ImVec2 half{(size.x - S(10)) / 2, size.y};
            if (pill("Open menu", half, !state.pending, strongFont)) client.requestMenu();
            ImGui::SetCursorScreenPos({origin.x + half.x + S(10), origin.y});
            if (primary("Activate##live", half, !state.pending, state.pending, true)) client.requestMenu(true);
        } else if (view && view->phase == Phase::Ready) {
            if (primary("Activate", size, client.idle(), !client.idle())) client.activate(std::to_string(view->game.pid));
        } else pill(view ? "Waiting for Fabric" : "Waiting for Minecraft", size, false, strongFont);
        if (live) {
            const char* extra = "Disconnect"; float ew = wide(smallFont, extra) + S(20), hover = 0;
            ImGui::SetCursorScreenPos({(w - ew) / 2, y + S(176)}); auto spot = ImGui::GetCursorScreenPos();
            bool clicked = press(extra, {ew, S(24)}, hover); write(smallFont, spot.x + S(10), spot.y + S(5), mix(look.sub, look.error, hover), extra);
            if (clicked) client.disconnect();
        }
        std::string version = files.version.empty() ? search.fallback.version : files.version;
        write(monoFont, S(PAD), h - S(24), mix(look.sub, look.bg, 0.3f), version.empty() ? "Foundation Client 1.0" : "Foundation Client 1.0  \xC2\xB7  GAME " + version);
        write(monoFont, w - S(PAD) - wide(monoFont, "FABRIC 1.21.11"), h - S(24), mix(look.sub, look.bg, 0.3f), "FABRIC 1.21.11");
    }
    // ------------------------------------------------------------------ settings
    void apply() { preferences.mods = pathFromUtf8(mods) == standard ? "" : mods; scanner.fallback(pathFromUtf8(mods)); save(); }
    std::string save() {
        RECT spot{};
        if (!IsIconic(window) && GetWindowRect(window, &spot)) {
            preferences.x = spot.left; preferences.y = spot.top;
            preferences.width = static_cast<int>(static_cast<float>(spot.right - spot.left) / uiScale);
            preferences.height = static_cast<int>(static_cast<float>(spot.bottom - spot.top) / uiScale);
        }
        try { saveUiPreferences(preferencePath, preferences); return {}; } catch (const std::exception& e) { return e.what(); }
    }
    /** A rounded card drawn behind whatever is placed inside it. */
    struct Card { ImVec2 start; float width; };
    Card beginCard(const char* title) {
        ImGui::Dummy({0, S(2)});
        Card c{ImGui::GetCursorScreenPos(), ImGui::GetContentRegionAvail().x};
        list()->ChannelsSplit(2); list()->ChannelsSetCurrent(1);
        ImGui::Indent(S(14)); ImGui::Dummy({0, S(6)});
        wrapped(monoFont, look.sub, title);
        ImGui::PushTextWrapPos(ImGui::GetCursorPosX() + c.width - S(28));
        return c;
    }
    void endCard(const Card& c) {
        ImGui::PopTextWrapPos();
        ImGui::Dummy({0, 0}); ImGui::Unindent(S(14));
        ImVec2 end{c.start.x + c.width, ImGui::GetCursorScreenPos().y - S(2)};
        list()->ChannelsSetCurrent(0);
        list()->AddRectFilled(c.start, end, col(look.panel, 0.92f), S(12));
        list()->AddRect(c.start, end, col(look.border), S(12));
        list()->AddRectFilledMultiColor({c.start.x + S(12), c.start.y + 1}, {end.x - S(12), c.start.y + S(14)}, col(WHITE, 0.03f), col(WHITE, 0.03f), 0, 0);
        list()->ChannelsMerge();
        ImGui::Dummy({0, S(2)});
    }
    void options(const ClientSnapshot& state) {
        float w = W(), h = H();
        ImGui::SetCursorScreenPos({S(PAD), S(BAR + 44)});
        ImGui::BeginChild("options", {w - S(PAD) - S(6), h - S(BAR + 44) - S(14)}, ImGuiChildFlags_None, ImGuiWindowFlags_NoBackground);
        ImGui::BeginChild("inner", {w - 2 * S(PAD), 0}, ImGuiChildFlags_AutoResizeY, ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoScrollWithMouse | ImGuiWindowFlags_NoBackground);
        auto mode = beginCard("ON-DEMAND MODE");
        wrapped(smallFont, look.sub, "Start Minecraft with a Fabric 1.21.11 profile, join a world, then click Activate. Self Destruct in the game's menu pauses Foundation until you activate it again.");
        endCard(mode);
        auto tools = beginCard("CONNECTION TOOLS");
        if (!state.connected) wrapped(smallFont, look.sub, "Activate Foundation to change these.");
        float width = ImGui::GetContentRegionAvail().x - S(14);
        for (int i = 0; i < 2; ++i) {
            const auto& info = moduleDefinitions()[static_cast<size_t>(i)]; auto module = moduleFor(state, info.id);
            if (!module) continue;
            ImGui::PushID(i); bool can = state.connected && !state.pending;
            if (draftRevision[i] != module->revision) { draft[i] = module->value; draftRevision[i] = module->revision; }
            ImGui::PushItemWidth(width);
            ImGui::BeginGroup();
            if (toggle(info.name, module->enabled, can)) client.change(*module, "enabled", module->enabled ? "0" : "1");
            ImGui::BeginDisabled(!can); ImGui::PushFont(smallFont); ImGui::SetNextItemWidth(width * 0.62f);
            ImGui::SliderInt("##value", &draft[i], info.minimum, info.maximum, i == 0 ? "Every %d ms" : "Keep %d events", ImGuiSliderFlags_AlwaysClamp);
            if (ImGui::IsItemDeactivatedAfterEdit() && draft[i] != module->value) client.change(*module, "value", std::to_string(draft[i]));
            float tallness = ImGui::GetItemRectSize().y;
            ImGui::PopFont(); ImGui::EndDisabled(); ImGui::SameLine();
            bool first = module->choice == info.firstChoice; std::string choice = first ? info.firstChoice : info.secondChoice; choice[0] = static_cast<char>(choice[0] - 32);
            if (pill((choice + "##choice").c_str(), {width - width * 0.62f - S(8), tallness}, can, smallFont)) client.change(*module, "choice", first ? info.secondChoice : info.firstChoice);
            if (i == 0 && module->enabled && state.connected) {
                char line[96]; snprintf(line, sizeof(line), "Answer time %.1f ms  \xC2\xB7  connected for %llu s", state.latencyMs, static_cast<unsigned long long>(state.stats.uptime / 1000));
                wrapped(smallFont, look.sub, line);
            }
            ImGui::EndGroup(); ImGui::PopItemWidth();
            ImGui::PopID();
        }
        endCard(tools);
        auto activity = beginCard("ACTIVITY");
        ImGui::PushStyleColor(ImGuiCol_ChildBg, col(look.bg, 0.6f)); ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(S(10), S(8)));
        ImGui::BeginChild("log", {width, S(150)}, ImGuiChildFlags_AlwaysUseWindowPadding); ImGui::PopStyleVar(); ImGui::PopStyleColor();
        bool bottom = ImGui::GetScrollY() >= ImGui::GetScrollMaxY() - 1;
        if (state.diagnostics.empty()) wrapped(smallFont, look.sub, "Nothing has happened yet.");
        for (const auto& line : state.diagnostics) wrapped(smallFont, look.sub, line);
        for (const auto& event : state.events) wrapped(smallFont, mix(look.sub, look.bg, 0.25f), "Game #" + std::to_string(event.sequence) + "  " + event.code);
        if (bottom) ImGui::SetScrollHereY(1);
        ImGui::EndChild();
        endCard(activity);
        auto appearance = beginCard("APPEARANCE");
        wrapped(smallFont, look.sub, "Colors follow the theme chosen in Foundation's in-game menu: Appearance, then Theme. Pick or edit one there and this window matches it.");
        {
            ImGui::Dummy({0, S(2)}); auto at = ImGui::GetCursorScreenPos();
            ImU32 swatches[]{look.accent, look.accent2, look.enabled, look.bg, look.panel, look.elevated, look.text, look.sub, look.error};
            for (int i = 0; i < 9; ++i) {
                ImVec2 a{at.x + S(22) * static_cast<float>(i), at.y}, b{a.x + S(16), a.y + S(16)};
                list()->AddRectFilled(a, b, col(swatches[i] | 0xff000000), S(5)); list()->AddRect(a, b, col(look.border), S(5));
            }
            ImGui::Dummy({width, S(18)});
        }
        endCard(appearance);
        auto file = beginCard("CONNECTION SETTINGS FILE"); wrapped(smallFont, look.sub, utf8(client.config().wstring())); endCard(file);
        ImGui::EndChild(); ImGui::EndChild();
    }
    void style() {
        auto& c = ImGui::GetStyle().Colors;
        auto set = [&](ImGuiCol_ id, ImU32 argb) { c[id] = ImGui::ColorConvertU32ToFloat4(col(argb)); };
        set(ImGuiCol_PopupBg, look.elevated); set(ImGuiCol_Text, look.text); set(ImGuiCol_TextDisabled, look.sub);
        set(ImGuiCol_Border, look.border); set(ImGuiCol_Separator, look.border); set(ImGuiCol_FrameBg, look.elevated);
        set(ImGuiCol_FrameBgHovered, mix(look.elevated, WHITE, 0.07f)); set(ImGuiCol_FrameBgActive, mix(look.elevated, WHITE, 0.07f));
        set(ImGuiCol_SliderGrab, look.accent); set(ImGuiCol_SliderGrabActive, mix(look.accent, WHITE, 0.2f));
        set(ImGuiCol_ScrollbarGrab, 0x40ffffff); set(ImGuiCol_ScrollbarGrabHovered, 0x60ffffff); set(ImGuiCol_ScrollbarGrabActive, 0x70ffffff);
    }
    void draw() {
        auto state = client.snapshot(); follow(); style(); feedback(state);
        ImGui::SetNextWindowPos({0, 0}); ImGui::SetNextWindowSize(ImGui::GetIO().DisplaySize);
        ImGui::Begin("Foundation Client", nullptr, ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoScrollWithMouse | ImGuiWindowFlags_NoBringToFrontOnFocus);
        backdrop(); bar(state); nav();
        if (page == 1) options(state);
        else home(state);
        toastFrame();
        ImGui::End();
    }
};
void theme() {
    ImGui::StyleColorsDark(); auto& style = ImGui::GetStyle();
    style.WindowPadding = {0, 0}; style.FramePadding = {12, 8}; style.ItemSpacing = {8, 8}; style.ItemInnerSpacing = {8, 6};
    style.WindowRounding = 0; style.ChildRounding = 10; style.FrameRounding = 10; style.PopupRounding = 10; style.GrabRounding = 8; style.GrabMinSize = 12;
    style.ScrollbarSize = 6; style.ScrollbarRounding = 3; style.WindowBorderSize = 0; style.ChildBorderSize = 0; style.FrameBorderSize = 1;
    style.ScaleAllSizes(uiScale);
    auto& c = style.Colors;
    c[ImGuiCol_WindowBg] = c[ImGuiCol_ChildBg] = ImVec4(0, 0, 0, 0);
    c[ImGuiCol_ScrollbarBg] = ImVec4(0, 0, 0, 0);
}
}
int runInterface(HINSTANCE instance, int show, ClientController& client, const std::filesystem::path& java, const std::filesystem::path& mods, const std::filesystem::path& preferencePath) {
    auto preferences = loadUiPreferences(preferencePath);
    ImGui_ImplWin32_EnableDpiAwareness();
    const bool placed = preferences.x != UiPreferences::unset;
    POINT home{};
    if (placed) home = {preferences.x, preferences.y};
    else GetCursorPos(&home);
    auto monitor = MonitorFromPoint(home, MONITOR_DEFAULTTONEAREST);
    MONITORINFO area{}; area.cbSize = sizeof(area); GetMonitorInfoW(monitor, &area);
    // Fit small screens too, whatever their scaling.
    uiScale = std::min(ImGui_ImplWin32_GetDpiScaleForMonitor(monitor), static_cast<float>(area.rcWork.bottom - area.rcWork.top) / (HEIGHT + 20));
    const float baseWidth = preferences.width != UiPreferences::unset ? static_cast<float>(preferences.width) : WIDTH;
    const float baseHeight = preferences.height != UiPreferences::unset ? static_cast<float>(preferences.height) : HEIGHT;
    const int width = static_cast<int>(std::min(S(baseWidth), static_cast<float>(area.rcWork.right - area.rcWork.left)));
    const int height = static_cast<int>(std::min(S(baseHeight), static_cast<float>(area.rcWork.bottom - area.rcWork.top)));
    const int x = placed ? preferences.x : (area.rcWork.left + area.rcWork.right - width) / 2, y = placed ? preferences.y : (area.rcWork.top + area.rcWork.bottom - height) / 2;
    struct Com { bool on = SUCCEEDED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED)); ~Com() { if (on) CoUninitialize(); } } com;
    Graphics renderer; graphics = &renderer;
    WNDCLASSW wc{}; wc.lpfnWndProc = windowProc; wc.hInstance = instance; wc.lpszClassName = L"InjectableFoundationImGui";
    wc.hCursor = LoadCursor(nullptr, IDC_ARROW);
    if (!RegisterClassW(&wc)) throw std::runtime_error("Cannot register frontend window.");
    dragLimit = static_cast<float>(width) - S(PAD + 64);
    HWND window = CreateWindowExW(WS_EX_APPWINDOW, wc.lpszClassName, L"Foundation Client 1.0", WS_POPUP | WS_THICKFRAME | WS_SYSMENU | WS_MINIMIZEBOX, x, y, width, height, nullptr, nullptr, instance, nullptr);
    if (!window) throw std::runtime_error("Cannot create frontend window.");
    constexpr DWORD cornerPreference = 33; const DWORD rounded = 2; // Windows 11 only. Older versions ignore it.
    DwmSetWindowAttribute(window, cornerPreference, &rounded, sizeof(rounded));
    bool contextCreated = false, win32Ready = false, dxReady = false;
    try {
        renderer.create(window);
        renderer.bloom = renderer.picture(assets::bloom, sizeof(assets::bloom)); renderer.logo = renderer.picture(assets::logo, sizeof(assets::logo), true);
        if (renderer.icon) for (WPARAM size : {ICON_SMALL, ICON_BIG}) SendMessageW(window, WM_SETICON, size, reinterpret_cast<LPARAM>(renderer.icon));
        IMGUI_CHECKVERSION(); ImGui::CreateContext(); contextCreated = true;
        auto& io = ImGui::GetIO(); io.ConfigFlags |= ImGuiConfigFlags_NavEnableKeyboard; io.IniFilename = nullptr; theme();
        auto font = [&](const unsigned char* data, size_t size, float pixels) {
            ImFontConfig config; config.FontDataOwnedByAtlas = false;
            return io.Fonts->AddFontFromMemoryTTF(const_cast<unsigned char*>(data), static_cast<int>(size), S(pixels), &config);
        };
        bodyFont = font(assets::interMedium, sizeof(assets::interMedium), 15); strongFont = font(assets::interSemibold, sizeof(assets::interSemibold), 16);
        smallFont = font(assets::interMedium, sizeof(assets::interMedium), 13); monoFont = font(assets::plexMono, sizeof(assets::plexMono), 12);
        if (!ImGui_ImplWin32_Init(window)) throw std::runtime_error("Cannot initialize Dear ImGui Win32 input.");
        win32Ready = true;
        if (!ImGui_ImplDX11_Init(renderer.device, renderer.context)) throw std::runtime_error("Cannot initialize Dear ImGui DirectX 11 renderer.");
        dxReady = true;
        auto folder = preferences.mods.empty() ? mods : pathFromUtf8(preferences.mods.c_str());
        GameScanner scanner(client.config(), distributionDirectory(), folder);
        View view{client, scanner, window, preferences, preferencePath, mods};
        snprintf(view.java, sizeof(view.java), "%s", utf8(java.wstring()).c_str());
        snprintf(view.mods, sizeof(view.mods), "%s", utf8(folder.wstring()).c_str());
        ShowWindow(window, show); UpdateWindow(window);
        while (!renderer.closing) {
            MSG message{};
            while (PeekMessageW(&message, nullptr, 0, 0, PM_REMOVE)) { TranslateMessage(&message); DispatchMessageW(&message); if (message.message == WM_QUIT) renderer.closing = true; }
            if (renderer.closing) break;
            const bool away = IsIconic(window) != FALSE;
            if (!away) renderer.resize();
            ImGui_ImplDX11_NewFrame(); ImGui_ImplWin32_NewFrame();
            if (away) io.DisplaySize = {static_cast<float>(width), static_cast<float>(height)}; // Keep working while minimized.
            ImGui::NewFrame(); view.draw(); ImGui::Render();
            if (away) { Sleep(150); continue; }
            ImVec4 clearColor = ImGui::ColorConvertU32ToFloat4(col(view.look.bg));
            const float clear[]{clearColor.x, clearColor.y, clearColor.z, 1}; renderer.context->OMSetRenderTargets(1, &renderer.target, nullptr);
            renderer.context->ClearRenderTargetView(renderer.target, clear); ImGui_ImplDX11_RenderDrawData(ImGui::GetDrawData());
            HRESULT present = renderer.swap->Present(1, 0);
            if (present == DXGI_ERROR_DEVICE_REMOVED || present == DXGI_ERROR_DEVICE_RESET) throw std::runtime_error("Display device was reset. Restart the app.");
            // Leave the graphics card to the game while it is in front.
            if (present == DXGI_STATUS_OCCLUDED || GetForegroundWindow() != window) Sleep(50);
        }
        auto problem = view.save();
        client.shutdown();
        if (!problem.empty()) MessageBoxA(window, problem.c_str(), "Preferences could not be saved", MB_OK | MB_ICONERROR);
        ImGui_ImplDX11_Shutdown(); dxReady = false; ImGui_ImplWin32_Shutdown(); win32Ready = false;
        ImGui::DestroyContext(); contextCreated = false; DestroyWindow(window); UnregisterClassW(wc.lpszClassName, instance); graphics = nullptr;
        return 0;
    } catch (...) {
        client.shutdown();
        if (dxReady) ImGui_ImplDX11_Shutdown();
        if (win32Ready) ImGui_ImplWin32_Shutdown();
        if (contextCreated) ImGui::DestroyContext();
        DestroyWindow(window); UnregisterClassW(wc.lpszClassName, instance); graphics = nullptr; throw;
    }
}
}
